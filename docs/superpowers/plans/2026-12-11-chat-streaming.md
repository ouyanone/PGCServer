# Streaming Chat Answers Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The Spring AI club assistant shows what it is doing and streams its answer into the chat panel.

**Architecture:** `SpringAiChatAssistant` keeps its one tool loop and gains an optional progress listener; with one, it
calls Claude through Spring AI's `stream()` and rebuilds the same `ChatResponse` the loop already handles. A new POST
endpoint writes server-sent events on the request's own thread. The panel reads them with `fetch`.

**Tech Stack:** Java 21, Spring Boot 4.1.3, Spring AI 2.0.3 (Reactor), Jackson 3; Angular 16, RxJS 7.5, Karma/Jasmine.

**Spec:** `docs/superpowers/specs/2026-12-11-chat-streaming-design.md` (approved 2026-12-11)

## Global Constraints

- Prerequisite: the speed fix (`feature-chat-speed`) is merged. Branch `feature-chat-streaming` from `main` in both
  PGCServer and PGCUI.
- `/webapi/chat` and `/webapi/chat/spring` keep their request, reply and behaviour. No new dependencies.
- Limits unchanged: 5 lookups (admins 15), 35 s deadline, 20 s total per Claude call including its stream, one attempt.
- Every stream ends with exactly one `done` or `refusal`. The panel never resends a question.
- Never log a question, an answer or a token.
- Run server tests with `mvn clean test` (VS Code leaves broken classes in `target/`). Known failures: server
  `ShiyuanApplicationTests.contextLoads`; UI 26 old specs.
- Both repos are public: scan every diff for secrets and personal data.

## Review Focus

1. A slow drip that keeps sending text past 20 s: the call must still be cut off. (Task 1)
2. Two threads writing to one response after a timeout. (Task 1: pieces are consumed on the request's thread)
3. A failure after the first byte, when the HTTP status can no longer change: the member must still get a message.
   (Task 2)
4. The member's question being refunded twice, or not at all. (Task 2)
5. A Chinese character or an event split across network pieces. (Task 3)

---

### Task 1: The assistant streams

**Files:**
- Create: `src/main/java/com/shiyuan/chat/springai/ChatProgress.java`, `ChatStatus.java` (same package)
- Modify: `src/main/java/com/shiyuan/chat/springai/SpringAiChatAssistant.java`
- Test: `FakeAnthropicServer.java` (modify), `SpringAiChatAssistantStreamTest.java`, `ChatStatusTest.java` (create)

**Interfaces — Produces:**
- `interface ChatProgress { void status(String text); void text(String delta); }`
- `String SpringAiChatAssistant.answer(String question, Optional<PlayerRef> me, List<ChatExchangeDto> history, String accessToken, ChatUsage usage, LocalDate today, ChatRole role, ChatProgress progress)`; `progress == null` is
  today's behaviour, and the existing overloads pass null.
- `ChatStatus.forTool(String toolName)`:

| Tool | Text |
|---|---|
| `get_standings`, `get_tournament_totals` | Checking standings… |
| `find_player`, `list_players`, `get_player_profile` | Looking up players… |
| `get_player_score_history`, `get_event_scores` | Checking scores… |
| `list_events`, `get_event_groups`, `list_tournaments`, `list_seasons`, `list_courses` | Checking events… |
| `get_event_rewards` | Checking rewards… |
| `get_club_news` | Reading club news… |
| `search_club_rules` | Reading the club rules… |
| starts with `admin_` | Updating the club's records… |
| anything else | Looking that up… |

- [ ] **Step 1:** `FakeAnthropicServer`: when a request has `"stream": true`, send the queued reply as Anthropic
  streaming events (`message_start` with the input and cache usage; per block `content_block_start` / `_delta` /
  `_stop`, text cut into pieces of 5 characters, tool input as `input_json_delta`, thinking with a `signature_delta`;
  `message_delta` with stop reason and output tokens; `message_stop`). Add `volatile long pieceDelayMillis` and
  `volatile int cutAfterEvents` (-1 = never; otherwise close the connection after that many events).
- [ ] **Step 2: Failing tests** (`RecordingProgress` collects `"status:…"` / `"text:…"` strings):
  - `plainAnswer_textArrivesInPieces`: more than one `text:`; joined, they equal the returned answer.
  - `lookup_statusThenText`: events are exactly one `status:Checking standings…`, then text.
  - `textBeforeLookup_thenStatus`: "Let me check." text pieces precede the status.
  - `secondRequest_carriesThinkingWithSignature`: content types `thinking`, `tool_use`; signature `sig-abc`; tool input
    `{"limit":5}`. No `text:` event contains the thinking.
  - `usageCounted`: two rounds of 1200/80 and 1500/20 give 2700 / 100 tokens, cost `0.006400`; cached tokens priced as in
    `SpringAiChatAssistantTest.cachedTokens_countedAndPriced`.
  - `maxTokensToolCall_notRun`, `sixthLookup_tooManyLookups`, `refusal_cannotHelp`, `memberAdminTool_neverCalled`.
  - `slowDrip_cutAt20s`: `pieceDelayMillis = 3000` on a long reply → `ModelUnavailableException` in 19-23 s, one request.
  - `connectionCut_modelUnavailable`; `adminCutAfterChange_stoppedMessage`.
  - `noProgress_requestNotStreamed`: no `"stream": true` in the request.
  - `ChatStatusTest`: every row of the table.
- [ ] **Step 3:** Run `mvn clean test -Dtest='SpringAiChatAssistantStreamTest,ChatStatusTest'` → FAIL (no such method).
- [ ] **Step 4: Implement.** In `call(...)`, when `progress != null`: consume `model.stream(prompt)` with
  `toIterable()` on the request's thread, capped in total by
  `takeUntilOther(Mono.delay(SpringAiModels.READ_TIMEOUT).flatMap(x -> Mono.error(new TimeoutException())))`, passing each
  piece's answer text (never thinking) to `progress.text`; `MessageAggregator.aggregate` supplies the whole reply. All
  failures become `ModelUnavailableException` carrying only the type name, as today. In `loop(...)`, call
  `progress.status(ChatStatus.forTool(first requested tool))` after the limit checks, just before the tools run.
- [ ] **Step 5:** Same command → PASS; then `mvn clean test` → only `contextLoads` fails.
- [ ] **Step 6: One real question** with a lookup through `EvalMcpServer` and real Claude (throwaway, about $0.02, not
  committed): a correct answer, no HTTP 400 on the second round.
  **Stop rule (spec section 10):** if thinking, tool calls or usage do not survive and there is no small fix, stop and
  tell the owner.
- [ ] **Step 7: Commit** `feat(chat): the assistant can stream its answer`

### Task 2: The streaming endpoint

**Files:**
- Create: `src/main/java/com/shiyuan/controller/ChatEvents.java`
- Modify: `src/main/java/com/shiyuan/controller/SpringAiChatController.java`
- Test: `ChatEventsTest.java`, `SpringAiChatStreamTest.java` (create)

**Interfaces:**
- Consumes: Task 1's `ChatProgress` and `answer(..., ChatProgress)`.
- Produces: `POST /webapi/chat/spring/stream`; each event is `event: <name>\ndata: <one line of JSON>\n\n`, UTF-8:
  `status` / `text` → `{"text":"…"}`; `done` / `refusal` → the `ChatResponse` JSON.
- `ChatEvents(HttpServletResponse, JsonMapper) implements ChatProgress`: `open()`, `done(ChatResponse)`,
  `refusal(ChatResponse)`, `OptionalLong firstTextMillis()`. Flushes after each event; after a failed write it goes
  quiet and never throws; after `done` or `refusal` it ignores everything.

- [ ] **Step 1: Failing tests.**
  - `ChatEventsTest`: `headers_eventStreamNoBuffering` (`text/event-stream;charset=UTF-8`, `Cache-Control: no-store`,
    `X-Accel-Buffering: no`); `newlinesAndChinese_oneDataLine`; `brokenConnection_neverThrows`; `onlyOneEnding`.
  - `SpringAiChatStreamTest` (MockMvc, beans mocked as in `SpringAiChatControllerTest`):
    - `signedOut_401`; `tooLong_400json`; `budgetAndDailyLimit_plainJson`; `tokenExpired_401jsonRefunded`: none is an
      event stream.
    - `answer_statusTextDone`: starts with `status` "thinking…", ends with one `done` carrying `answer` and `tools`;
      history saved, budget recorded.
    - `modelFails_refusalUnavailable`: one `refusal`, refunded exactly once, history not saved.
    - `mcpRejectsToken_refusalSignin`: refunded exactly once.
    - `unexpectedError_refusalUnavailable`: refunded once; the log has the exception type and not the question.
    - `historySaveFails_stillEnds`: exactly one ending.
    - `logLine_hasTimings`: `firstMs=` and `totalMs=`; no question, answer or token.
- [ ] **Step 2:** Run `mvn clean test -Dtest='ChatEventsTest,SpringAiChatStreamTest'` → FAIL.
- [ ] **Step 3: Implement.** Share the checks and the closing budget/log code between the two endpoints rather than
  copying them. Order: length, budget, daily limit, player, token renewal, then `open()` and status "thinking…". The
  plain endpoint's log line gains `totalMs=`.
- [ ] **Step 4:** Same command → PASS; `SpringAiChatControllerTest` unchanged and green; `mvn clean test` → only
  `contextLoads` fails.
- [ ] **Step 5: Commit** `feat(chat): streaming endpoint for the club assistant`

### Task 3: The panel's stream reader (PGCUI)

**Files:**
- Create: `src/app/services/sse-parser.ts`, `sse-parser.spec.ts`
- Modify: `src/app/services/chat.service.ts`, `chat.service.spec.ts`

**Interfaces — Produces:**
- `class SseParser { push(chunk: string): { event: string; data: string }[] }`
- `type ChatEvent = { kind: 'status' | 'text'; text: string } | { kind: 'done'; answer: string } | { kind: 'refusal'; refusal: string; message?: string } | { kind: 'dropped' }`
- `ChatService.askStream(question: string): Observable<ChatEvent>`: completes after `done`, `refusal` or `dropped`;
  unsubscribing aborts the request.

- [ ] **Step 1: Failing tests.**
  - `sse-parser.spec.ts`: two events in one chunk; one event over three chunks; `\r\n` line ends; an unfinished event
    is not returned.
  - `chat.service.spec.ts` (stub `window.fetch` with a `ReadableStream` of bytes): POSTs to
    `/webapi/chat/spring/stream` with `credentials: 'include'`; `status`, `text`, `done` arrive in order; a Chinese
    character split between two byte chunks arrives whole; plain JSON refusal → `refusal`; 401 → `refusal` `signin`;
    failure before any reply → `refusal` `unavailable`; stream ending or failing without an ending → `dropped`.
- [ ] **Step 2:** Run `npx ng test --watch=false --browsers=ChromeHeadless --include='src/app/services/**/*.spec.ts'` → FAIL.
- [ ] **Step 3:** Implement with `fetch`, `ReadableStream.getReader()` and one `TextDecoder` using `{ stream: true }`.
- [ ] **Step 4:** Same command → PASS.
- [ ] **Step 5: Commit** `feat(chat): read streamed answers`

### Task 4: The panel shows the stream (PGCUI)

**Files:** Modify `src/app/component/chat-panel/chat-panel.component.ts`, `.html`, `.css` and `.spec.ts`

**Interfaces:** Consumes Task 3's `ChatEvent` and `askStream`. The `sdk` variant keeps using `ask`.

- [ ] **Step 1: Failing tests:** `springai uses askStream, sdk uses ask`; `status replaces thinking…`;
  `text grows in the answer`; `status after text clears the text`; `done replaces the text with the final answer`;
  `refusal clears the text and shows its message`; `dropped clears the text and shows the reload message`, exactly "The
  connection dropped before the answer finished. It may have been saved: reload the page before asking again.";
  `dropped does not resend`; `ten quick pieces render at most twice in 100 ms` (`fakeAsync`); `script tag in streamed
  text is not rendered as a script`; `follows the text unless scrolled up` (more than 40 px from the bottom).
- [ ] **Step 2:** Run `npx ng test --watch=false --browsers=ChromeHeadless --include='src/app/component/chat-panel/**/*.spec.ts'` → FAIL.
- [ ] **Step 3:** Implement; render streamed text at most every 100 ms, through the existing `render()` and
  `[innerHTML]`. Input stays disabled until the stream completes.
- [ ] **Step 4:** Same command → PASS; full UI run → no new failures beyond the known 26; `npm run build` exits 0.
- [ ] **Step 5: Commit** `feat(chat): show answers as they are written`

### Task 5: Gates

- [ ] **Step 1:** `AgentEvalTest`: `-Deval.stream=true` uses the streaming path with a do-nothing `ChatProgress`; the
  report label becomes `agent-stream-…`. Commit `test(eval): agent eval can stream`.
- [ ] **Step 2:** `mvn test -Deval.exclude= -Dgroups=eval -Dtest=AgentEvalTest -Deval.stream=true` (about $0.35) → at
  least 19 of 20. Commit the report.
- [ ] **Step 3: Owner, locally:** both chats, an English and a Chinese question, an admin change, closing the page
  midway (the answer is in the history afterwards).
- [ ] **Step 4:** Final whole-branch review of both repos, fix pass, PRs; merge on the owner's go-ahead.

### Task 6: Release (each step with the owner's go-ahead)

- [ ] **Step 1:** Deploy with the `pgc-deploy-aws` skill: database backup, the old WAR archived and checksum-verified,
  new WAR from both `main` branches.
- [ ] **Step 2: Verify on pgcgolf.club:** site 200; signed-out POST to `/webapi/chat/spring/stream` is 401; the owner sees
  the text arrive gradually, on a computer and a phone. If it arrives all at once, nginx is buffering: report before
  changing any nginx setting. Rollback: the previous WAR.
- [ ] **Step 3:** Read `firstMs` / `totalMs` from the log for a few questions; PROGRESS.md entry; memory notes.

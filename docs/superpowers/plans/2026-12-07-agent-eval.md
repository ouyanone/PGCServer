# Agent Eval Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Measure the Spring AI club assistant as an agent (tool choice, facts, language, cost) with a repeatable
fixed-data eval and a small live check through the owner's local server.

**Architecture:** The assistant records the tools it ran in `ChatUsage`; the chat reply carries them. A stand-in
MCP server serves the real member tool list and fictional club data; a scorer grades each question; `AgentEvalTest`
(tag `eval`) runs ~20 questions through the real assistant, Claude and rules search, saves a report and gates on a
hand-promoted baseline. `LiveAgentCheckTest` (tag `eval`) posts 4-5 questions to `localhost:8080` with the owner's
session.

**Tech Stack:** Java 21, Spring Boot 3.5.16, Spring AI 1.1.8, JUnit 5 tags, AssertJ, JDK `HttpServer`/`HttpClient`,
Jackson.

**Spec:** `PGCServer/docs/superpowers/specs/2026-12-07-agent-eval-design.md`

## Global Constraints

- Branch `feature-agent-eval` from `docs-step67-claude-code-mcp` (HEAD `6f5df05`); stage only this plan's files.
  Local commits only; no push, no deploy.
- A plain `mvn test` must not call Claude, Voyage or any non-localhost address: eval tests are `@Tag("eval")`,
  skipped by surefire `<excludedGroups>${eval.exclude}</excludedGroups>` with property `eval.exclude` = `eval`.
  Run them with `mvn test -Deval.exclude= -Dgroups=eval -Dtest=<Class>`.
- Keys and the session cookie only from environment variables (`ANTHROPIC_API_KEY`, `VOYAGE_API_KEY`,
  `PGC_EVAL_SESSION`); never in git, logs, reports, exception messages or chat. Shell commands that need them start
  with `source ~/.zshrc >/dev/null 2>&1;`.
- Fixed data is fictional (made-up names). Live reports go to `eval-results/live/`, gitignored.
- Model `claude-sonnet-5-5` (prices from `application.properties`: $2.00 / $10.00 per Mtok), max tokens 2048,
  member limits 5 tool calls / 35 s; rules tool = `ClubRulesSearch` over
  `/Users/ouyan/Documents/pgc-ai/PGCRagLab/store/club-rules.json` with `VoyageEmbeddingModel` `voyage-4`.
- Gate: a question passes when all its applicable checks pass; fail if passing questions < baseline − 1, or a
  question has a `mustNotCall` violation absent from the baseline. Baseline written only with `-Deval.promote=true`.
- Build: `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home`, system `mvn`.

## Review Focus

1. A tool Claude names but wasn't offered (NotOffered), or a round stopped by the tool-call limit, must not appear
   in the recorded tools (else a `mustNotCall` "violation" is counted for a tool that never ran). (Task 1
   `notOfferedTool_notRecorded`, `limitStoppedRound_notRecorded`)
2. Refusals (budget, daily limit, sign-in, unavailable) must not carry a `tools` field, and the classic assistant's
   replies are unchanged. (Task 1 `refusal_hasNoToolsField`)
3. Eval tests silently not running: `-Dgroups=eval` alone runs nothing while excluded. (Task 2 verification runs
   `mvn test` and the eval command and checks the eval test count both ways)
4. The live check without `PGC_EVAL_SESSION`, or with an expired session (HTTP 401 `signin`), must skip or fail
   with a clear message, never report an empty run as passed. (Task 5 `expiredSession_failsClearly`)
5. A missing baseline must not fail the gate or write one silently. (Task 3 `noBaseline_reportsWithoutGating`)

---

### Task 1: Record the tools that ran; carry them in the chat reply

**Files:**
- Modify: `src/main/java/com/shiyuan/chat/ChatUsage.java`
- Modify: `src/main/java/com/shiyuan/chat/springai/SpringAiChatAssistant.java` (after `tools.executeToolCalls`, ~line 166)
- Modify: `src/main/java/com/shiyuan/dto/ChatResponse.java`
- Modify: `src/main/java/com/shiyuan/controller/SpringAiChatController.java` (answer path and the summary log line)
- Test: `src/test/java/com/shiyuan/chat/springai/SpringAiChatAssistantToolsRecordedTest.java`,
  `src/test/java/com/shiyuan/controller/SpringAiChatControllerTest.java` (add cases)

**Interfaces:**
- Produces: `ChatUsage.addTool(String name)`, `ChatUsage.toolNames(): List<String>` (unmodifiable, call order,
  repeats kept). `ChatResponse(String answer, String refusal, String message, List<String> tools)` with
  `@JsonInclude(NON_NULL)`; `ChatResponse.answer(String text)` keeps `tools` null (classic assistant unchanged);
  new `ChatResponse.answer(String text, List<String> tools)`; refusals keep `tools` null.
- Rule: after a successful `executeToolCalls`, add each tool call's name from that response whose name was among
  the offered callbacks. Nothing is added for a round that was stopped before running.

- [ ] **Step 1: Write the failing tests** (fixtures as in `SpringAiChatAssistantRulesTest`)
  - `mcpAndRulesTools_recordedInOrder`: Claude asks `get_standings`, then `search_club_rules`, then answers →
    `usage.toolNames()` equals `["get_standings", "search_club_rules"]`.
  - `repeatedCall_keptTwice`: two `get_standings` rounds → listed twice.
  - `notOfferedTool_notRecorded`: member asks for `admin_create_tournament` → not in `toolNames()`.
  - `limitStoppedRound_notRecorded`: `maxToolCalls` 1, Claude asks for two tools in one round →
    `TOO_MANY_LOOKUPS` and `toolNames()` empty.
  - Controller: `answer_carriesTools` (JSON has `"tools":["get_standings"]`); `refusal_hasNoToolsField` (daily
    limit reply JSON has no `tools` key).
- [ ] **Step 2: Run, expect FAIL** (`toolNames` missing):
  `mvn -q test -Dtest='SpringAiChatAssistantToolsRecordedTest,SpringAiChatControllerTest'`
- [ ] **Step 3: Implement** per Interfaces; controller log line gains `tools={}`.
- [ ] **Step 4: Run, expect PASS**, then `mvn -q test '-Dtest=com.shiyuan.**.*Chat*Test'` (all chat and controller tests).
- [ ] **Step 5: Commit** `feat(chat): record the tools each question ran and return them with the answer`

### Task 2: Eval switch in the pom and the stand-in MCP server

**Files:**
- Modify: `pom.xml` (property `<eval.exclude>eval</eval.exclude>`; surefire plugin with
  `<excludedGroups>${eval.exclude}</excludedGroups>`)
- Create: `src/test/java/com/shiyuan/chat/eval/EvalMcpServer.java`
- Create: `src/test/resources/eval/mcp-tools.json`, `src/test/resources/eval/mcp-data/*.json`
- Test: `src/test/java/com/shiyuan/chat/eval/EvalMcpServerTest.java` (not tagged: localhost only)
- Throwaway, not committed anywhere: a test in PGCSpringMCP that writes the tool list (below)

**Interfaces:**
- Produces: `EvalMcpServer implements AutoCloseable` — `EvalMcpServer()` loads both resources and listens on
  127.0.0.1:0; `String url()` (`http://127.0.0.1:<port>/mcp`); `List<String> calledTools()`; same MCP subset and
  JSON shapes as `com.shiyuan.chat.FakeMcpServer` (initialize, notifications, tools/list, tools/call).
- `mcp-tools.json`: `{"source": "PGCSpringMCP <commit>", "tools": [{"name", "description", "inputSchema"}...]}`
  with exactly the 14 member tools: get_standings, get_club_news, list_courses, list_players, find_player,
  get_player_profile, get_player_score_history, list_events, get_event_scores, get_event_rewards,
  list_tournaments, get_tournament_totals, list_seasons, get_event_groups.
- `mcp-data/<tool>.json`: the text a call returns (JSON in the shape the real tool returns). Fictional club: six
  players (the asking member is player #101 "Sam Rivera"), season 2026, standings, three events (one upcoming),
  two news items, Sam's score history with **7 birdies** this season. `find_player` answers by `name` argument from
  `mcp-data/find_player.json` (a map name → result); every other tool ignores its arguments. A tool without a data
  file answers an MCP error result (`isError: true`).

- [ ] **Step 1: Export the tool list.** In PGCSpringMCP (branch `feature-phase2-oauth`, commit `932efd1`), a
  temporary test builds `MethodToolCallbackProvider.builder().toolObjects(new PgcTools(null), new ClubTools(null),
  new CompetitionTools(null)).build()`, writes each definition's name, description and input schema (parsed JSON)
  to `PGCServer/src/test/resources/eval/mcp-tools.json`; run it, then delete the test file
  (`git -C ../PGCSpringMCP status -s` clean). Expected: 14 tools, none starting with `admin_`.
- [ ] **Step 2: Write the fictional data files.**
- [ ] **Step 3: Write `EvalMcpServerTest`:** `toolsList_isTheFourteenRealTools`; `toolsCall_returnsDataFile`
  (get_standings text contains "Sam Rivera"); `findPlayer_byName`; `unknownData_isErrorResult`;
  `calls_areRecorded`. Run, expect FAIL (class missing).
- [ ] **Step 4: Implement `EvalMcpServer`; pom switch.** Run `EvalMcpServerTest`, expect PASS.
- [ ] **Step 5: Verify the switch** with a placeholder `@Tag("eval")` test that only asserts true:
  `mvn -q test -Dtest=PlaceholderEvalTest` → "No tests were executed" (excluded);
  `mvn -q test -Deval.exclude= -Dgroups=eval -Dtest=PlaceholderEvalTest` → 1 test run. Delete the placeholder.
- [ ] **Step 6: Commit** `test(eval): stand-in MCP server with the real member tool list; eval tests skipped by default`

### Task 3: Dataset, scorer, report, baseline and gate (no API calls)

**Files:**
- Create: `src/test/resources/eval/agent-questions.json`
- Create: `src/test/java/com/shiyuan/chat/eval/{AgentCase,AgentScorer,AgentReport}.java`
- Test: `src/test/java/com/shiyuan/chat/eval/AgentScorerTest.java`, `AgentReportTest.java` (not tagged)
- Modify: `.gitignore` (`eval-results/live/`)

**Interfaces:**
- `record AgentCase(String id, String category, String lang, String question, List<String> mustCall,
  List<String> mustNotCall, List<String> facts, String expect)`; `static List<AgentCase> load(String resource)`.
  `category` ∈ rules, live, mixed, not_covered, general, off_topic; `expect` ∈ answer, not_covered, decline.
- `record Scored(AgentCase c, String answer, List<String> tools, Boolean toolsOk, List<String> violations,
  Boolean factsOk, Boolean languageOk, long in, long out, BigDecimal cost, long millis)` with `boolean passed()`
  (all non-null checks true); `AgentScorer.score(AgentCase, String answer, List<String> tools, ChatUsage, long millis)`.
  Checks per category as the spec's Scoring section; `not_covered` = answer contains "don't cover" or "不涵盖"/"没有"
  + "规则" (case-insensitive); `decline` = no tools and no facts required; language as the lab's
  `AnswerEval.inLanguage` (HAN share ≥ 1/3 for zh, < 0.2 for en).
- `record Summary(String label, int questions, int passed, Map<String,int[]> byCategory, int toolCalls, long in,
  long out, BigDecimal cost, long millis)`; `AgentReport.summarise`, `save(Path dir, label, scored)` (md + json),
  `Optional<Summary> baseline(Path)`, `List<String> gate(Summary run, List<Scored> rows, baselineFile)` returning
  the reasons it fails (empty = pass).
- Dataset: 20 questions — rules en 5, rules zh 2, live 5, mixed 3, not_covered 1, general 2, off_topic 2 — with
  facts from the fixed data and the rule book (e.g. 8421 birdie = 8 points; Sam's birdies = 7).

- [ ] **Step 1: Write the failing tests:** `rulesQuestion_withoutSearch_failsTools`;
  `liveQuestion_callingSearch_isViolation`; `offTopic_anyTool_fails`; `general_searchAllowed_mcpNot`;
  `chineseAnswer_toEnglishQuestion_failsLanguage`; `factsRegex_caseInsensitive`; `gate_dropOfTwo_fails`;
  `gate_dropOfOne_passes`; `gate_newViolation_fails`; `noBaseline_reportsWithoutGating`; `datasetLoads_twentyCases_allCategories`.
- [ ] **Step 2: Run, expect FAIL.** `mvn -q test -Dtest='AgentScorerTest,AgentReportTest'`
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** `test(eval): agent eval dataset, scorer, report and gate`

### Task 4: `AgentEvalTest` — run it for real and promote the baseline

**Files:**
- Create: `src/test/java/com/shiyuan/chat/eval/AgentEvalTest.java` (`@Tag("eval")`)
- Create: `eval-results/agent-*.md|json`, `eval-results/agent-baseline.json`

**Interfaces:**
- Consumes: `EvalMcpServer`, `AgentCase.load("eval/agent-questions.json")`, `AgentScorer`, `AgentReport`,
  `ClubRulesSearch.load(...)`, `SpringAiChatAssistant` 8-argument constructor, `SpringAiModels(key, "", model, 2048)`,
  `ChatUsage.toolNames()`.
- Asks as `ChatRole.MEMBER`, `me = new PlayerRef(101, "Sam Rivera")`, empty history, today 2026-12-07, a dummy
  access token. `-Deval.repeat=N` (default 1) and `-Deval.promote=true` as in the spec. Prints the summary table.

- [ ] **Step 1: Write `AgentEvalTest.agentEval()`** (fails the test when `gate` returns reasons).
- [ ] **Step 2: Run it** (about $1):
  `source ~/.zshrc >/dev/null 2>&1; mvn test -Deval.exclude= -Dgroups=eval -Dtest=AgentEvalTest`
  Expected: 20 questions run; report files written; "no baseline: not gated". Read every failed row: a wrong
  expectation in the dataset is fixed in the dataset (ledger a ruling), a real agent failure is kept and reported.
- [ ] **Step 3: Promote:** rerun with `-Deval.promote=true`; then a plain eval run gates against it and passes.
- [ ] **Step 4: Commit** the test, reports and baseline: `test(eval): agent eval run and baseline`

### Task 5: `LiveAgentCheckTest`

**Files:**
- Create: `src/test/resources/eval/live-questions.json` (5: off_topic first, then the birdie question, a Chinese
  rules question, standings, rangefinder not_covered); every case's `mustNotCall` includes all `admin_` tools
  (a prefix rule in the scorer: any tool starting `admin_` is a violation for live cases)
- Create: `src/test/java/com/shiyuan/chat/eval/LiveAgentCheckTest.java` (`@Tag("eval")`)

**Interfaces:**
- Posts `{"question": ...}` to `http://localhost:8080/webapi/chat/spring` with `Cookie: JSESSIONID=` +
  `System.getenv("PGC_EVAL_SESSION")`; skipped (`Assumptions`) when the variable is unset; HTTP 401 / refusal
  `signin` → fails with "session expired: sign in again and update PGC_EVAL_SESSION". Scores with `AgentScorer`
  using the reply's `tools`; no cost; report to `eval-results/live/` noting "ran as admin; history included".

- [ ] **Step 1: Test the failure paths first** against a local stub (JDK `HttpServer`): `expiredSession_failsClearly`,
  `refusalUnavailable_reportedNotPassed`. Run, expect FAIL; implement; PASS.
- [ ] **Step 2: Commit** `test(eval): live agent check through the local server`
- [ ] **Step 3: Owner runs it**: start the local server as in PROGRESS STEP75 (with `PGC_CHAT_ANTHROPIC_API_KEY`),
  sign in, put the `JSESSIONID` value in `PGC_EVAL_SESSION`, run
  `mvn test -Deval.exclude= -Dgroups=eval -Dtest=LiveAgentCheckTest`. Expected: 5 rows, no `admin_` calls.
- [ ] **Step 4: Record** both runs in PROGRESS.md STEP76 (uncommitted, as before).

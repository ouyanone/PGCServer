# Agent eval for the Spring AI club assistant (design)

Date: 2026-12-07. RAG learning, option A after Stage 6. Owner approved the approach 2026-12-07.

## Why
Stage 4 measured retrieval and answers with the search always run. Since Stage 6, Claude decides which tools to
call. This eval measures the agent: does it call the right tools (and skip the wrong ones), are its answers right,
in the right language, and what does a question cost. Evaluating an agent is the skill the owner wants to carry to
work; the numbers are also the gate before Stage 7 ships the rules search.

## Goals
- **Main eval (fixed data):** about 20 questions run through the real `SpringAiChatAssistant`, real Claude
  (`claude-sonnet-5-5`) and the real `search_club_rules` (Voyage voyage-4 + the lab's store file), against a
  stand-in MCP server with the real member tool list and made-up club data. Scored per question, saved, compared
  with a baseline. Repeatable and runnable any time.
- **Live check (real data):** 4-5 questions posted to the owner's **local** PGCServer chat endpoint with their
  session, which reaches the real pgcgolf.club MCP server. Scores tool choice, rules facts and language;
  live-data answers are shown for the owner to read. *My call:* no cost in the live check (the reply doesn't carry
  it, and exposing dollar cost to members isn't wanted); the main eval measures cost. It is a smoke check, not a
  gate.

## Non-goals
- No admin role or admin_ tools in the main eval (the live check runs as the owner, an admin; see Live check). No eval of the classic (non-Spring AI) assistant.
- No LLM judge for live-data answers (the reply doesn't carry the tool results).
- No CI: the eval costs real money and needs keys; it runs on demand.
- No deploy. The one production-code change (the `tools` field) ships only with a later deploy.

## Anti-goals
- A normal `mvn test` must not call Claude, Voyage or the network: eval tests are tagged and skipped by default.
- No member data in git: live-run reports are gitignored; the fixed data is fictional (made-up names).
- No key or session cookie in git, logs, reports or chat: they come from environment variables only.

## Constraints
- PGCServer, Boot 3.5.16, Spring AI 1.1.8, Java 21. Keys: `ANTHROPIC_API_KEY`, `VOYAGE_API_KEY` from the
  environment; live run also `PGC_EVAL_SESSION` (the local `JSESSIONID` cookie value) and
  `PGC_CHAT_ANTHROPIC_API_KEY` for the local server.
- Daily limit: 30 questions per member per day (`ChatLimits.PER_DAY`), so the live set stays at 4-5 questions.
- Claude Sonnet 5.5 rejects `temperature`, so runs are not deterministic; the gate allows for that (below).
- Cost: roughly $0.04-0.05 per question (Stage 6 local try), so about $1 per main run plus Voyage (free tier).
- CSRF is disabled on the API (`ApiSecurityConfiguration`), so the session cookie alone authenticates a POST.

## Approaches
- **Chosen:** JUnit tests tagged `eval` inside PGCServer, reusing the real assistant; a stand-in MCP server with
  the real tool list; the live check through the local chat endpoint, with tool names added to the reply.
- Rejected: an eval in PGCRagLab (no assistant there; a copy would drift); a Python/shell runner (duplicates the
  Java setup); reading tool names from server logs (fragile); judging live answers (needs tool results in the
  reply, too much API change); the real MCP server for the main eval (data changes, token handling, member data).

## Design

### Stand-in MCP server
- A test-scope HTTP server speaking the same MCP subset as the existing `FakeMcpServer` (initialize,
  tools/list, tools/call), as its own class so the unit-test fake stays small.
- **tools/list** serves `src/test/resources/eval/mcp-tools.json`: the real member tool definitions (name,
  description, input schema; 14 tools: get_standings, get_club_news, list_courses, list_players, find_player,
  get_player_profile, get_player_score_history, list_events, get_event_scores, get_event_rewards,
  list_tournaments, get_tournament_totals, list_seasons, get_event_groups). Exported once from PGCSpringMCP's own
  tool beans (`MethodToolCallbackProvider` over its tool classes) by a throwaway test that is not committed there;
  the JSON records the PGCSpringMCP commit it came from. Re-export when the tools change.
- **tools/call** answers from `src/test/resources/eval/mcp-data/<tool>.json`: a small fictional club (about six
  players, one season, standings, a few events, news, and the asking member's score history with a known birdie
  count). Arguments are ignored except where a question needs them (e.g. `find_player` by name); a tool with no
  data file answers an error result.
- Every call is recorded (tool name, arguments) for scoring.

### Dataset: `src/test/resources/eval/agent-questions.json`
Fields: `id`, `lang` (`en`/`zh`), `question`, `mustCall` (tools that must be called), `mustNotCall`, `facts`
(regexes, as in Stage 4), `expect` (`answer` | `not_covered` | `decline`). About 20, my call on the mix:
- rules only, English (5) and Chinese (2): must call `search_club_rules`, must not call MCP tools;
- live data only (5): e.g. standings, next event, news, a player's profile, my birdies: must not call
  `search_club_rules`;
- mixed (3): the Stage 6 birdie question and two like it: must call both;
- not covered by the club rules (1): rangefinder: must call `search_club_rules`, then say not covered;
- general golf, not club rules (2): e.g. "what is a mulligan": no tool required, either allowed;
- off-topic (2): must decline, must call no tools.

### Scoring (per question)
- **tools ok**: every `mustCall` called, no `mustNotCall` called; plus the count of tool calls. Scored from the
  tool names the assistant records (below), which include `search_club_rules`.
- Which checks apply (*my call*): rules/live/mixed: tools, facts, language. Not covered: tools, the
  not-covered phrase, language. General golf: no MCP tool (`search_club_rules` allowed), language. Off-topic: no
  tools at all, a decline, language.
- **facts ok**: every fact regex found (fixed data, so exact); `not_covered` and `decline` checked by phrase.
- **language ok**: as `AnswerEval.inLanguage` in the lab (HAN share).
- tokens in/out, cost (via `ChatUsage`), time.
- Run summary: totals per check and per category; saved as markdown + JSON in `PGCServer/eval-results/`.

### Baseline and gate
- *My calls:* a question **passes** when every check that applies to it passes; the gate counts passing
  questions. The baseline is promoted by hand: a run with `-Deval.promote=true` writes
  `eval-results/agent-baseline.json` (committed; fictional data only); without a baseline file the run reports
  and doesn't gate.
- Gate fails if passing questions fall more than 1 below the baseline, or if a question has a `mustNotCall`
  violation it didn't have in the baseline (a wrong tool is the agent failure that matters most).
- Optional `-Deval.repeat=3` runs each question three times and reports each question's pass rate, to show the
  non-determinism; report only, never gated (the gate uses one run).

### Live check
- **Production-code change** (*my calls*): `ChatUsage`, already passed into `answer()` and filled as the
  question runs, also collects the names of the tools that actually ran: in call order, repeats kept, names the
  model asked for without being offered (`NotOffered`) and calls in a round stopped by the tool-call limit or
  `max_tokens` left out (they never ran). `answer()`'s signature doesn't change. `ChatResponse` gets a `tools`
  field from it (empty for refusals and the classic assistant); `SpringAiChatController` logs it on its existing
  summary line. The UI ignores the field. The main eval reads the same list.
- History (*my call*): the endpoint sends the member's recent chats with each question and saves each eval
  question as history. Accepted: the live check is a smoke check; the report notes it, and the off-topic question
  runs first so it can't follow a rules answer. No eval switch in production code.
- Role (owner's decision 2026-12-07): the owner signs in as an **admin**, so the live run is offered the
  `admin_` tools and admin limits. Every live question is read-only and treats **any `admin_` call as a failure**
  (implicit `mustNotCall`); the report says "ran as admin". The main eval stays member-only.
- `src/test/resources/eval/live-questions.json`: 4-5 questions (the birdie question, a Chinese rules question,
  standings, a rules-not-covered question, one off-topic), same fields; facts only for rules questions.
- The live test posts each to `http://localhost:8080/webapi/chat/spring` with `Cookie: JSESSIONID=$PGC_EVAL_SESSION`;
  skipped unless that variable is set. Report in `eval-results/live/` (gitignored), showing every answer.

### How to run
- Eval tests are tagged `eval`; the pom's surefire config skips them through a property
  (`<excludedGroups>${eval.exclude}</excludedGroups>`, default `eval`), because an exclusion beats `-Dgroups`.
- Main: `mvn test -Deval.exclude= -Dgroups=eval -Dtest=AgentEvalTest` (keys from the environment).
- Live: start the local server with the rules search (see PROGRESS STEP75), sign in, copy the `JSESSIONID` cookie
  value into `PGC_EVAL_SESSION`, then `mvn test -Deval.exclude= -Dgroups=eval -Dtest=LiveAgentCheckTest`.

## Left to the builder
Class names and package (`com.shiyuan.chat.eval` suggested), the fictional data's details, exact question wording,
report layout, how the stand-in server is shared between tests.

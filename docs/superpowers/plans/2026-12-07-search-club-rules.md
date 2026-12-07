# search_club_rules (RAG Stage 6) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Give the Spring AI club assistant a `search_club_rules` tool that searches the club rule book (Voyage
voyage-4 embeddings, `SimpleVectorStore` file), so Claude decides when to look rules up and can combine them with
the MCP tools' live data.

**Architecture:** The lab (PGCRagLab) embeds the two rule files with voyage-4 and saves a `SimpleVectorStore` JSON
file. PGCServer loads that file at startup when `pgc.chat.rules.store-file` is set, embeds each search query with
its own `VoyageEmbeddingModel`, and offers the tool beside the MCP tools. Unset (production), nothing changes.

**Tech Stack:** Java 21, Spring Boot 3.5.16, Spring AI 1.1.8 (`spring-ai-vector-store`), JUnit 5, AssertJ, JDK
`HttpServer` stubs.

**Spec:** `PGCServer/docs/superpowers/specs/2026-12-07-search-club-rules-design.md`

## Global Constraints

- Local only. No deploy, no push. PGCServer commits go on a new local branch `feature-rag-club-rules`, cut from the
  current HEAD (`docs-step67-claude-code-mcp`); stage only this plan's files: the working tree has unrelated
  uncommitted changes that must stay uncommitted.
- PGCRagLab changes stay uncommitted (the owner commits the lab when asked; Stage 5 is also uncommitted).
- Model `voyage-4`, endpoint `https://api.voyageai.com/v1/embeddings`, `input_type` `query` for questions and
  `document` for chunks, 1024 dimensions.
- Keys only from the environment (`VOYAGE_API_KEY`) or `pgc.chat.rules.voyage-api-key`; never in git, logs,
  exception messages or chat. Voyage errors carry the HTTP status only, never the body.
- PGCServer Voyage client: connect 10 s, read 10 s, no retry.
- With `pgc.chat.rules.store-file` unset, the assistant's tools and system prompt are byte-for-byte today's.
- Tool name `search_club_rules`; failure reply exactly `Rule search is unavailable right now.`
- Build: `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home`, system `mvn` (no `./mvnw`).
  Shell commands that need the key start with `source ~/.zshrc >/dev/null 2>&1;`.

## Review Focus

1. Voyage down or the key rejected (401) mid-question: the tool answers the failure text and Claude still
   answers; the member's question is not ended. (Task 3 `searchFailure_returnsUnavailable`, Task 4
   `rulesToolFailure_claudeStillAnswers`)
2. Claude calls the tool with a blank or missing `query`: no Voyage call, a reply asking for a query. (Task 3
   `blankQuery_noEmbeddingCall`)
3. `store-file` set to a path that doesn't exist: startup fails with a message naming the path, not a vague NPE
   at the first question. (Task 3 `missingStoreFile_failsNamingThePath`)
4. Feature unset: request to Claude identical to today (no tool, no prompt line). (Task 4
   `unconfigured_noRulesToolNoPromptLine`)
5. Deadline already passed when Claude asks for a rules search: the question ends as for MCP tools, Voyage never
   called. (Task 4 `deadlinePassed_beforeRulesSearch_modelUnavailable`)

---

### Task 1: Lab — export the rule-book store embedded with voyage-4

**Files:**
- Already written: `PGCRagLab/src/main/java/club/pgcgolf/raglab/VoyageEmbeddingModel.java`,
  `PGCRagLab/src/test/java/club/pgcgolf/raglab/Stage6VoyageCompareTest.java` (comparison already run)
- Create: `PGCRagLab/src/test/java/club/pgcgolf/raglab/Stage6ExportStoreTest.java`

**Interfaces:**
- Consumes: `Corpus.headingSections(Path)`, `Corpus.DIR`, `VoyageEmbeddingModel.fromEnvironment(String)`,
  `prefetchDocuments(List<Document>)`, `prefetchQueries(List<String>)`.
- Produces: `PGCRagLab/store/club-rules.json` (a `SimpleVectorStore.save` file; chunks from
  `team-play-rules.md` and `game-rules.md` only, metadata `source`, `breadcrumb`, `hash`).

- [ ] **Step 1: Write `Stage6ExportStoreTest.exportsTheRuleBook()`**
  Builds chunks from `Corpus.DIR.resolve("team-play-rules.md")` and `Corpus.DIR.resolve("game-rules.md")`,
  prefetches them, `Corpus.store(voyage, chunks).save(new File("store/club-rules.json"))`, then loads it into a
  fresh `SimpleVectorStore` with a new voyage-4 model and asserts:
  ```java
  assertThat(chunks).allSatisfy(d -> assertThat(d.getMetadata().get(Corpus.SOURCE)).isNotEqualTo("admin-manual.md"));
  List<Document> top = Corpus.search(loaded, "How many 8421 points is a birdie worth?", 1);
  assertThat(top.get(0).getText()).contains("8421");
  assertThat(Corpus.search(loaded, "每个洞最多可以打几杆？", 1).get(0).getMetadata().get(Corpus.SOURCE)).isEqualTo("game-rules.md");
  ```
  Prints chunk count, file size, Voyage requests and tokens.
- [ ] **Step 2: Run it**
  Run: `cd PGCRagLab && source ~/.zshrc >/dev/null 2>&1; mvn -q test -Dtest=Stage6ExportStoreTest`
  Expected: PASS; `store/club-rules.json` exists; `git status` does not list it (gitignored).

### Task 2: PGCServer — `VoyageEmbeddingModel`

**Files:**
- Create branch: `git switch -c feature-rag-club-rules`
- Modify: `PGCServer/pom.xml` (add `org.springframework.ai:spring-ai-vector-store`, version from the BOM)
- Create: `PGCServer/src/main/java/com/shiyuan/chat/springai/VoyageEmbeddingModel.java`
- Test: `PGCServer/src/test/java/com/shiyuan/chat/springai/VoyageEmbeddingModelTest.java`

**Interfaces:**
- Produces: `public VoyageEmbeddingModel(String baseUrl, String apiKey, String model)` (`implements
  EmbeddingModel`); `static final String URL = "https://api.voyageai.com/v1"`; `embed(String)` → query,
  `embed(Document)` and `call(EmbeddingRequest)` → document; `dimensions()` returns 1024. Port of the lab class
  without prefetch, caches, counters or 429 retry. Blank key → `IllegalStateException`.

- [ ] **Step 1: Write the failing tests** (JDK `HttpServer` stub on port 0 that records the request body and
  `Authorization` header and replies with a canned `{"data":[{"embedding":[...1024 floats],"index":0}],"usage":{"total_tokens":3}}`)
  - `embedString_sendsQueryInputType`: body has `"model":"voyage-4"`, `"input_type":"query"`, `"input":["q"]`;
    header `Bearer test-key`; result length 1024.
  - `embedDocument_sendsDocumentInputType`: `"input_type":"document"`.
  - `call_keepsOrderByIndex`: stub replies indexes `[1, 0]`; results come back in input order.
  - `httpError_messageHasStatusOnly`: stub replies 401 with body `{"detail":"secret-echo"}`; thrown message
    contains `401` and not `secret-echo`.
  - `blankKey_rejected`.
- [ ] **Step 2: Run, expect FAIL** (class missing)
  Run: `cd PGCServer && mvn -q test -Dtest=VoyageEmbeddingModelTest`
- [ ] **Step 3: Implement** per Interfaces and Global Constraints.
- [ ] **Step 4: Run, expect PASS**
- [ ] **Step 5: Commit** `pom.xml`, the class, the test: `feat(chat): Voyage embedding model for club rules search`

### Task 3: PGCServer — `ClubRulesSearch` and the `search_club_rules` tool

**Files:**
- Create: `PGCServer/src/main/java/com/shiyuan/chat/springai/ClubRulesSearch.java`
- Test: `PGCServer/src/test/java/com/shiyuan/chat/springai/ClubRulesSearchTest.java`

**Interfaces:**
- Consumes: any `EmbeddingModel` (Task 2's in production; a fake in tests).
- Produces:
  - `public static ClubRulesSearch load(Path storeFile, EmbeddingModel model)`: missing file →
    `IllegalStateException("club rules store file not found: " + storeFile)`.
  - `public ToolCallback tool()`: name `search_club_rules`; input schema
    `{"type":"object","properties":{"query":{"type":"string"}},"required":["query"]}`; description tells Claude it
    searches the PGC club's own rule book (team play Red vs Blue, High-Low, 8421; the club's game rules, mostly in
    Chinese) and returns numbered sections (wording left to the builder).
  - `public static final String UNAVAILABLE = "Rule search is unavailable right now."`, `NO_QUERY = "Give a query
    to search the club rules."`, `NOTHING_FOUND = "No matching club rules found."`
  - Tool reply: top 4 chunks as `[1] <text>\n\n[2] <text>…` (chunk text already starts with its breadcrumb).
    Any `RuntimeException` from embedding or search → `UNAVAILABLE` (logged with type only).

- [ ] **Step 1: Write the failing tests.** Fake `EmbeddingModel`: maps known texts to fixed 3-number vectors; a
  flag makes it throw. Each test writes a `SimpleVectorStore` with 5 chunks to a `@TempDir` file, then `load`s it.
  - `search_returnsTopFourNumbered`: reply starts with `[1] `, contains `[4] `, not `[5] `; the closest chunk is `[1]`.
  - `searchFailure_returnsUnavailable`: reply equals `UNAVAILABLE`.
  - `blankQuery_noEmbeddingCall`: inputs `{"query":"  "}` and `{}` → `NO_QUERY`; fake saw no query embed call.
  - `missingStoreFile_failsNamingThePath`: message contains the path.
  - `toolDefinition_nameAndSchema`: name `search_club_rules`; schema requires `query`.
- [ ] **Step 2: Run, expect FAIL.** `mvn -q test -Dtest=ClubRulesSearchTest`
- [ ] **Step 3: Implement** (`SimpleVectorStore.builder(model).build()` then `load(file)`; Jackson to read the
  tool input).
- [ ] **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** `feat(chat): search_club_rules tool over the rule-book store`

### Task 4: PGCServer — offer the tool, prompt line, config

**Files:**
- Modify: `PGCServer/src/main/java/com/shiyuan/chat/ChatPrompt.java`
- Modify: `PGCServer/src/main/java/com/shiyuan/chat/springai/SpringAiChatAssistant.java`
- Modify: `PGCServer/src/main/java/com/shiyuan/chat/springai/SpringAiChatConfig.java`
- Test: `PGCServer/src/test/java/com/shiyuan/chat/springai/SpringAiChatAssistantRulesTest.java`, plus a
  `ChatPrompt` assertion in the same file

**Interfaces:**
- Consumes: `ClubRulesSearch.load`, `.tool()`, `UNAVAILABLE` (Task 3); `VoyageEmbeddingModel` (Task 2).
- Produces:
  - `ChatPrompt.system(Optional<PlayerRef> me, LocalDate today, ChatRole role, boolean rulesTool)`; the existing
    3-argument method calls it with `false`. When `true`, append exactly:
    `- For questions about the club's own rules (team play, High-Low, 8421, game rules), call search_club_rules and answer from what it returns. If it returns nothing relevant, say the club rules don't cover that.\n`
  - `SpringAiChatAssistant`: a new constructor = the `QuestionLimits` one `(models, pricing, modelId,
    memberLimits, adminLimits, mcpUrl, clock)` plus a trailing `ToolCallback rulesTool` (nullable; both existing
    constructors delegate with `null`; tests build with `new QuestionLimits(5, Duration.ofSeconds(35))`). When non-null it is appended to
    the offered callbacks after the MCP ones, wrapped so `checkDeadline(giveUpAt, limits)` runs before each call,
    and `messages(...)` passes `rulesTool != null` to `ChatPrompt`.
  - `SpringAiChatConfig.springAiChatAssistant(...)` gains `@Value("${pgc.chat.rules.store-file:}") String
    rulesStoreFile` and `@Value("${pgc.chat.rules.voyage-api-key:}") String voyageKey`; blank store file →
    `null` tool; otherwise `ClubRulesSearch.load(Path.of(rulesStoreFile), new VoyageEmbeddingModel(
    VoyageEmbeddingModel.URL, voyageKey, "voyage-4")).tool()`.

- [ ] **Step 1: Write the failing tests** (same fixtures as `SpringAiChatAssistantTest`: `FakeAnthropicServer`,
  `FakeMcpServer`; rules tool = a `ClubRulesSearch` over a temp store with a fake embedding model)
  - `rulesTool_offeredAfterMcpTools_andPromptLine`: first request's `tools` last name is `search_club_rules`;
    `system` contains `call search_club_rules`.
  - `rulesToolRound_thenAnswer_noMcpCall`: Claude replies `toolUse("toolu_1","search_club_rules","{\"query\":\"8421 birdie\"}",…)`
    then text; answer returned; `mcp.count("tools/call") == 0`; the tool_result sent back contains `[1] `.
  - `rulesToolFailure_claudeStillAnswers`: fake embedding throws; tool_result contains `UNAVAILABLE`; answer returned.
  - `adminGetsRulesToolToo`: `ChatRole.ADMIN` request lists `search_club_rules`.
  - `unconfigured_noRulesToolNoPromptLine`: `rulesTool == null`; no tool named `search_club_rules`; `system`
    equals `ChatPrompt.system(me, TODAY, MEMBER)` from before the change (assert it lacks `search_club_rules`).
  - `deadlinePassed_beforeRulesSearch_modelUnavailable`: clock that jumps past the deadline after the first model
    call; `ModelUnavailableException`; fake embedding never called.
- [ ] **Step 2: Run, expect FAIL.** `mvn -q test -Dtest=SpringAiChatAssistantRulesTest`
- [ ] **Step 3: Implement** per Interfaces.
- [ ] **Step 4: Run the chat tests, expect PASS** (new and existing):
  `mvn -q test -Dtest='com.shiyuan.chat.**.*Test'`
- [ ] **Step 5: Run the full suite:** `mvn test` — expect BUILD SUCCESS (report any pre-existing failure by name).
- [ ] **Step 6: Commit** `feat(chat): offer search_club_rules in the Spring AI assistant when configured`

### Task 5: Try it locally and record it

**Files:**
- Modify: `PGCServer/PROGRESS.md` (append STEP75; not committed with the feature unless the owner asks, as with
  STEP68–74)
- Modify: `PGCRagLab/LEARNING-PLAN.md` (Stage 6 "Done when": the changed question and the Voyage choice)

- [ ] **Step 1: Run PGCServer locally** with the local profile and the feature on:
  `source ~/.zshrc >/dev/null 2>&1; mvn spring-boot:run -Dspring-boot.run.profiles=local -Dspring-boot.run.arguments="--pgc.chat.rules.store-file=../PGCRagLab/store/club-rules.json --pgc.chat.rules.voyage-api-key=${VOYAGE_API_KEY}"`
  Expected: starts; no key in the log.
- [ ] **Step 2: The owner signs in to the local UI and asks, in the Spring AI chat:** "How many 8421 points is a
  birdie worth, and how many birdies did I make this season?" Then one Chinese rules question and one non-rules
  question ("Who leads the standings?").
  Expected: the first uses `search_club_rules` and `get_player_score_history` and is right; the Chinese one is
  answered from `game-rules.md`; the standings question does not call `search_club_rules`.
- [ ] **Step 3: Record** what happened (tools called, answers, tokens) in PROGRESS.md STEP75 and the lab plan.

# Spring Boot 4.1 + Spring AI 2 + Tomcat 11 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Move PGCServer to Spring Boot 4.1 / Spring Framework 7 / Jackson 3 / Spring AI 2.0, run it on Tomcat 11
installed beside Tomcat 10.1, then move PGCRagLab to the same stack.

**Architecture:** A migration, not a feature: each step keeps the existing behaviour, proven by the existing suite
plus a few new tests that pin what a migration can silently break (JSON shape, security rules, retries, the store
file). Behaviour of the assistant is gated by the agent eval and the owner's live check on both chat editions.
The server switch is a systemd-unit change with the old unit and Tomcat 10.1 kept for rollback.

**Tech Stack:** Java 21, Spring Boot 4.1.x, Spring Framework 7, Spring Security 7, Hibernate 7, Jackson 3
(`tools.jackson`), Spring AI 2.0.x, `com.anthropic:anthropic-java` (BOM version), MCP Java SDK, Tomcat 11.0.x,
Amazon Linux + systemd + nginx.

**Spec:** `PGCServer/docs/superpowers/specs/2026-12-11-boot4-spring-ai2-design.md`

## Global Constraints

- Branch `feature-boot4-spring-ai2` from `main` in PGCServer (and later in PGCRagLab); local commits; push / PR /
  merge / deploy only at the steps that say so, each with the owner's go-ahead for production steps.
- No behaviour change for members or admins (except the accepted one-time sign-out at the Tomcat switch).
- Keep: 20 s per Claude call, Anthropic SDK retries 0 (one attempt), 35 s question deadline, reading every reply
  generation, the MCP error wrapping, the `search_club_rules` failure text, practice/playoff rules.
- `anthropic-java`: the version Spring AI 2's BOM brings; fix our code if it breaks; pin only if the BOM's version is
  older than 3.2.0.
- Test bar: full suite green except the known `ShiyuanApplicationTests.contextLoads` (no DB password in the test
  environment). Because that test can't load the context, every code task also **starts the app locally**
  (`mvn spring-boot:run -Dspring-boot.run.profiles=local`, keys from env) and checks `GET /webapi/events` → 200.
- Secrets: the DB password only in `/etc/pgc/chatbot.properties` on the server and in `application-local.properties`
  locally; keys only from env; nothing secret in commits, logs, chat.
- iCloud duplicates: run `mvn clean` before builds if `target/` contains " 2"/" 3" files.
- Build: `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home`, system `mvn`.

## Review Focus

1. JSON the UI reads changes shape under Jackson 3 (dates as arrays, a `@JsonIgnore`d field appearing, null fields
   appearing): the UI breaks silently. (Task 1 `JsonShapeTest`)
2. Security rules drift under Spring Security 7 (static files, public GETs, `/webapi/admin/**`): pages blank or admin
   endpoints open. (Task 1 `SecurityRulesTest`)
3. The Anthropic SDK retries or waits longer than 20 s under Spring AI 2: questions exceed nginx's 60 s. (Task 4
   `modelError_oneAttempt_modelUnavailable` stays green; new `SpringAiModelsTest.readTimeoutIs20s_retriesOff`)
4. The rule-book store written by Spring AI 1.1.8 fails to load under 2.x: startup fails on the server. (Task 4
   `storeFileFromSpringAi1_loads`)
5. Large uploads cut off on Tomcat 11 (`maxPostSize`): photo/video uploads fail. (Task 6 verification: owner uploads
   a photo; config diff shows `maxPostSize="-1"`)

---

### Task 1: Pin today's behaviour (before changing anything)

**Files:**
- Test: `src/test/java/com/shiyuan/JsonShapeTest.java`, `src/test/java/com/shiyuan/config/SecurityRulesTest.java`
  (MockMvc, like `SpringAiChatControllerTest`; skip any rule `ApiSecurityConfigurationTest` already pins)

- [ ] **Step 1: Write the tests on Boot 3.5 (they must pass now):**
  - `JsonShapeTest`: serialise an `Event` (with season, course, tournament, eventDate 2026-12-13, eventType PLAYOFF,
    pointMultiple 3) and a `PlayerScoreHistory` round with the app's `ObjectMapper` bean; assert `"eventDate":"2026-12-13"`,
    `"eventType":"PLAYOFF"`, `"pointMultiple":3`, no `"tournament"` key, `ChatResponse.answer("x")` has no `tools`
    key and `refusal(...)` has no `answer` key.
  - `SecurityRulesTest`: anonymous `GET /webapi/events` → not 401/403; anonymous `POST /webapi/admin/points/calculate`
    → 401; anonymous `GET /main.js`-style static path → not 401/403; anonymous `POST /webapi/chat/spring` → 401.
- [ ] **Step 2: Run, expect PASS on Boot 3.5** (`mvn -q test -Dtest='JsonShapeTest,SecurityRulesTest'`). A failure
  here means the test is wrong, not the app.
- [ ] **Step 3: Commit** `test: pin JSON shape and security rules before the Boot 4 upgrade`

### Task 2: Spring Boot 4.1

**Files:** `pom.xml`; `src/main/java/com/shiyuan/config/SecurityConfiguration.java` (the `AntPathRequestMatcher`
usage), `ApiSecurityConfiguration.java`; anything the compiler or Hibernate 7 flags; `src/test/...` compile fixes.

- [ ] **Step 1:** parent → latest 4.1.x; starters to Boot 4 names (webmvc, webservices, security-oauth2-client /
  -resource-server, restclient where `RestClient.Builder` is injected; `spring-boot-starter-tomcat` stays `provided`);
  Spring AI BOM stays 1.1.8 **only if** it compiles on Boot 4, otherwise this task and Task 4 merge (ledger a ruling).
- [ ] **Step 2:** replace `AntPathRequestMatcher` with `PathPatternRequestMatcher` (or `requestMatchers(String...)`);
  fix Security 7 / Hibernate 7 compile and runtime errors.
- [ ] **Step 3: Verify:** full suite (expect only `contextLoads`), `JsonShapeTest` + `SecurityRulesTest` green; local
  start with the local profile; `curl localhost:8080/webapi/events` → 200 JSON.
- [ ] **Step 4: Commit** `build: Spring Boot 4.1`

### Task 3: Jackson 3

**Files:** `ChatResponse.java`, `McpGateway.java`, `AnthropicModelGateway.java`, `SpringAiChatAssistant.java`,
`ClubRulesSearch.java`, the eval and fake-server test classes (list in the spec); annotation imports unchanged.

- [ ] **Step 1:** `com.fasterxml.jackson.databind` → `tools.jackson.databind` (and `core`), adapting to Jackson 3's
  API differences (unchecked exceptions, `JsonMapper` builder, `asText`/`asString`). Any app-wide `ObjectMapper`
  customisation keeps today's date output (Task 1 pins it).
- [ ] **Step 2: Verify:** full suite; `JsonShapeTest` green; local start; `/webapi/events` and
  `/webapi/players/{id}/score-history` JSON identical to `main`'s for the same local data (diff the two responses).
- [ ] **Step 3: Commit** `build: Jackson 3`

### Task 4: Spring AI 2.0

**Files:** `pom.xml` (BOM 2.0.x, `anthropic-java` from the BOM), `chat/springai/SpringAiModels.java`,
`McpToolsSession.java`, `SpringAiChatAssistant.java`, `VoyageEmbeddingModel.java`, `ClubRulesSearch.java`,
`chat/AnthropicModelGateway.java` (SDK edition, if the SDK API moved); tests.
Test: `SpringAiModelsTest`, new `ClubRulesSearchTest.storeFileFromSpringAi1_loads`, existing suites.

**Interfaces:** `SpringAiModels(String key, String baseUrl, String model, long maxTokens)` and the `Supplier<ChatModel>`
shape stay, so `SpringAiChatAssistant` and its tests keep their constructors.

- [ ] **Step 1: Failing tests first:**
  - `ClubRulesSearchTest.storeFileFromSpringAi1_loads`: a 3-chunk store fixture in Spring AI 1.1.8's
    `SimpleVectorStore` JSON format (`src/test/resources/stores/spring-ai-1.1.8-store.json`, generated now on 1.1.8
    by a one-off test run, made-up text) loads and searches.
  - `SpringAiModelsTest.readTimeoutIs20s_retriesOff`: a `FakeAnthropicServer` that delays 25 s (or answers 529) →
    one request only and `ModelUnavailableException` within ~21 s.
  Run on 1.1.8: both pass (they describe today). Commit the fixture.
- [ ] **Step 2:** BOM → latest 2.0.x; rebuild `SpringAiModels` on Spring AI 2's Anthropic API with the Global
  Constraints' timeout/retry/base-URL values; move MCP client / tool-callback / `ToolCallingManager` imports to their
  2.x packages; adapt `EmbeddingModel` / `SimpleVectorStore` usage.
- [ ] **Step 3: Verify:** full suite incl. `storeFileFromSpringAi1_loads` and `readTimeoutIs20s_retriesOff` (if the
  1.1.8 fixture doesn't load, ledger it: the store is re-exported in Task 7 and shipped with the deploy); local start
  with the rules store (`--pgc.chat.rules.store-file=…/PGCRagLab/store/club-rules.json`, Voyage key env) — clean
  start means the real store loaded.
- [ ] **Step 4: Commit** `build: Spring AI 2.0`

### Task 5: Gates on both chat editions

**Files:** `src/test/java/com/shiyuan/chat/eval/LiveAgentCheckTest.java` (`-Deval.chatPath`, default
`/webapi/chat/spring`), `LiveChatClient` (path from the test).

- [ ] **Step 1:** add `-Deval.chatPath`; report label includes the edition (`live-spring-…` / `live-sdk-…`).
  Commit `test(eval): live check can target either chat edition`.
- [ ] **Step 2: Agent eval** (`mvn test -Deval.exclude= -Dgroups=eval -Dtest=AgentEvalTest`, ~$0.35): gate passes
  against `eval-results/agent-baseline.json` (≥ 19 of 20, no new forbidden-tool call). Commit the report.
- [ ] **Step 3: Owner's local checks** (local server with keys and the store): live check on `/webapi/chat/spring`
  and on `/webapi/chat` (5/5 each); smoke: sign-in, both chats, an admin event save (type change), a photo upload,
  score history with the practice toggle.
- [ ] **Step 4:** final whole-branch review (fresh reviewer), fix pass, then PR → `main`, merge (owner's go-ahead).

### Task 6: Server cutover to Tomcat 11 (each numbered step with the owner's go-ahead)

**Files (local):** `.claude/skills/pgc-deploy-aws/SKILL.md` (Tomcat folder read from `systemctl show tomcat -p
Environment` → `CATALINA_BASE`; no hard-coded path).

- [ ] **Step 1:** production DB backup (backup skill).
- [ ] **Step 2:** download the latest Tomcat 11.0.x tarball from `dlcdn.apache.org` with its `.sha512`; verify; unpack
  to `/myApp/apache-tomcat-11.0.<n>`; remove its `webapps/{docs,examples,host-manager,manager}`; in `conf/server.xml`
  set the HTTP connector to `port="8888" protocol="HTTP/1.1" connectionTimeout="20000" redirectPort="8443"
  maxParameterCount="1000" maxPostSize="-1"` and keep only that connector active. Expected: `diff` of the two
  connectors shows identical attributes.
- [ ] **Step 3:** build the WAR from `main` (deploy skill steps 1–3); copy to the new Tomcat's `webapps/ROOT.war`.
- [ ] **Step 4:** back up `/etc/systemd/system/tomcat.service` as `tomcat.service.<date>`; rewrite the unit's
  `CATALINA_HOME`/`CATALINA_BASE`/`CATALINA_PID`/`ExecStart`/`ExecStop` and `Description` to the new folder;
  `daemon-reload`; `systemctl restart tomcat`.
- [ ] **Step 5: Verify:** site 200; journal shows a clean start; `/webapi/events`; sign-in; both chats (tools in the
  log line); an admin save; a photo upload; no DB password in logs. On any failure: restore the unit backup,
  `daemon-reload`, restart (Tomcat 10.1), and report.
- [ ] **Step 6:** logrotate rule for the new `catalina.out`; update the deploy skill as in Files; note in the
  CloudWatch plan that log paths moved.

### Task 7: PGCRagLab on Boot 4.1 + Spring AI 2

**Files:** `PGCRagLab/pom.xml`, `src/main/java/**` (Ollama, Anthropic, PgVectorStore, Voyage, Jackson), tests.

- [ ] **Step 1:** branch `feature-boot4-spring-ai2`; same three upgrades.
- [ ] **Step 2: Verify:** Stage 1, 2, 5 tests; `Stage4RetrievalEvalTest` scores unchanged (74/95/100%, MRR
  0.74/0.82/0.84 for headings + breadcrumb); `Stage6VoyageCompareTest` voyage-4 row unchanged; `Stage4AnswerEvalTest`
  gate passes (paid, ~$0.30).
- [ ] **Step 3:** re-run `Stage6ExportStoreTest`; compare the new `club-rules.json` with the deployed one (same ids,
  texts, vectors within 1e-6). Different → deploy it to `/etc/pgc/` with a Tomcat restart (owner's go-ahead);
  identical → nothing to deploy.
- [ ] **Step 4:** commit; push to the private PGCRagLab repo (owner's go-ahead).

### Task 8: Records

- [ ] PROGRESS.md STEP80 (versions, gates, cutover, rollback path, what was removed); memory notes for the new
  Tomcat path and the deploy skill change; after the owner's say-so, a later step removes Tomcat 10.1.

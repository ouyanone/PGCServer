# PGCServer on Spring Boot 4.1 + Spring AI 2.0, served by Tomcat 11 (design)

Date: 2026-12-11. Owner's request and decisions from the conversation of 2026-12-11.

## Why
The owner wants the club assistant on the **latest Spring AI 2**. Spring AI 2 requires Spring Boot 4 (Spring
Framework 7), and Boot 4 requires Servlet 6.1, i.e. **Tomcat 11** for the external-Tomcat WAR deployment. As a side
effect PGCServer leaves Spring Boot 3.5, which reached end of open-source support on 2026-06-30.

## Goals
1. PGCServer on Spring Boot 4.1.x, Spring Framework 7, Jackson 3, Spring Security 7, Hibernate 7, Spring AI 2.0.x.
2. Both assistant editions keep working: the Anthropic-SDK edition (`ChatAssistant`, `/webapi/chat`) and the Spring AI
   edition (`SpringAiChatAssistant`, `/webapi/chat/spring`, with MCP tools and `search_club_rules`).
3. The server runs the new WAR on **Tomcat 11** installed **side by side**; Tomcat 10.1 stays installed and untouched
   as the rollback path.
4. PGCRagLab moves to Boot 4.1 + Spring AI 2.0 as the project's last step, so the rule-book store file is written and
   read by the same Spring AI major version.

## Owner's decision on sessions (builder check, 2026-12-11)
The new Tomcat starts with no saved sessions, and Spring Security 7 can't read sessions saved by version 6, so every
signed-in member is signed out once at the switch (and again on a rollback). The owner accepts this; no members will
be using the site during the upgrade, so no special timing or announcement is needed.

## Non-goals
- No new features, no behaviour change for members or admins.
- No switch to a self-contained jar (owner chose to keep the external Tomcat).
- PGCSpringMCP and PGCUI unchanged (PGCSpringMCP is already on Boot 4.1.2 / Spring AI 2.0.2).

## Anti-goals
- A behaviour change slipping through because "it compiles": the assistant's tool choice and answers are gated by
  the agent eval, not just the unit tests.
- Losing the way back: Tomcat 10.1, its `webapps/ROOT.war` and the systemd unit's previous form stay restorable in
  one step until the owner says to remove them.
- Any secret in git, logs or chat (the database password lives only in `/etc/pgc/chatbot.properties`).

## Approaches (owner chose 1)
1. **Straight to PGCServer**: one branch, Boot 4.1 → Jackson 3 → Spring AI 2 as separate commits, each proven by the
   full test suite; then the agent eval and the owner's local live check; then Tomcat 11 side by side and the
   deploy; then the lab. *Chosen*: fastest path to Spring AI 2 in the app; PGCSpringMCP shows the Spring AI 2
   patterns; the eval catches behaviour changes.
2. Lab first, then PGCServer. Rejected as a detour: the lab's code (embeddings, vector stores) overlaps little with
   the assistant's (chat, tools, MCP).
- Ruled out earlier: Tomcat 11 first with Boot 3.5 (unsupported: Boot 3.5 targets Servlet 6.0 / Tomcat 10.1);
  self-contained jar (owner prefers keeping the external Tomcat with 10.1 as fallback).

## Constraints and facts
- Server: Amazon Linux, Java 21 (Corretto), nginx forwards the site to `127.0.0.1:8888`; systemd unit `tomcat`
  (`CATALINA_HOME`/`CATALINA_BASE` `/myApp/apache-tomcat-10.1.30`, `catalina.sh run`, runs as root).
- Tomcat 10.1's only setting that matters: HTTP connector on **8888**, `connectionTimeout="20000"`,
  `maxParameterCount="1000"`, **`maxPostSize="-1"`** (large photo/video uploads). No `setenv.sh`. Host `localhost`,
  `appBase="webapps"`, `unpackWARs`/`autoDeploy` true.
- Uploaded photos live in `/opt/pgc/photos` (outside Tomcat); config and the rule-book store in `/etc/pgc/`
  (imported by `application.properties`). Both are unaffected by the Tomcat switch.
- `conf/uploads/` in Tomcat 10.1 holds 17 unrelated files the app doesn't use; they stay with 10.1.
- Dependencies today: starters web, web-services, data-jpa, data-jdbc, security, oauth2-resource-server; spring-security
  oauth2-client and oauth2-jose; `com.anthropic:anthropic-java:3.2.0`; spring-ai-anthropic, spring-ai-mcp,
  spring-ai-vector-store (BOM 1.1.8); mysql-connector-j, mssql-jdbc (runtime); thumbnailator; devtools; tomcat
  starter `provided`.
- Jackson: entity annotations (`com.fasterxml.jackson.annotation`) keep their package in Jackson 3; code using
  `ObjectMapper`/`JsonNode` (`McpGateway`, `AnthropicModelGateway`, `SpringAiChatAssistant`, `ClubRulesSearch`,
  `ChatResponse` and several tests/fakes) moves to `tools.jackson`.
- Spring AI 2's Anthropic integration is built on the official Anthropic Java SDK; the SDK edition uses
  `anthropic-java` directly. Both must use **one** `anthropic-java` version (the one Spring AI 2's BOM brings).
- Disk: 3.4 GB free; Tomcat 11 plus one WAR is about 150 MB.

## Design

### Code (PGCServer, branch `feature-boot4-spring-ai2`)
Three commits, each with the full suite green (only the known `contextLoads` error, which needs a database password
the test environment doesn't have):
1. **Spring Boot 4.1.x**: parent version; starters renamed per the Boot 4 migration guide (e.g. web → webmvc, the
   OAuth2 starters' new names, the RestClient starter where `RestClient.Builder` is injected); Spring Security 7 and
   Hibernate 7 adjustments; the `provided` Tomcat starter targets Tomcat 11. Jackson stays on 2 only if Boot 4 still
   supports that combination cleanly; otherwise commit 2 is folded in.
2. **Jackson 3**: `com.fasterxml.jackson.databind` → `tools.jackson.databind` in code and tests; annotation imports
   unchanged.
3. **Spring AI 2.0.x**: BOM bump; `SpringAiModels` rebuilt on Spring AI 2's Anthropic API (keeping: model id, max
   tokens, no temperature, base URL override for the fake server, a single attempt with no automatic retries, the 35 s deadline);
   MCP client and tool-callback classes at their new packages; `VoyageEmbeddingModel`/`ClubRulesSearch` on the 2.x
   `EmbeddingModel`/`SimpleVectorStore` APIs; `anthropic-java` aligned with the BOM.
   - *My call (builder check):* keep the **20 s per-call read timeout** and set the Anthropic SDK's own retries to
     **0** in both editions; the 35 s question deadline + 20 s per call is what keeps a question inside nginx's 60 s.
   - *My call:* follow the BOM's `anthropic-java` version; if it breaks `AnthropicModelGateway` (the SDK edition),
     fix our code rather than pin a different version; pin only if the BOM's version is older than 3.2.0.

### Early checks (first day, before the bulk of the work)
- The existing `club-rules.json` (written by Spring AI 1.1.8) loads under Spring AI 2's `SimpleVectorStore`. If not,
  re-export it from the lab in step 4 before deploying, and ship it with the deploy.
- Spring AI 2's MCP client talks to the production MCP server (PGCSpringMCP, Spring AI 2.0.2): checked locally with
  the stand-in server (protocol handshake) and in the owner's live check (real server).

### Gates before deploy
- Full suite: all tests pass except the known `contextLoads`.
- **Agent eval** (`AgentEvalTest`, fixed data): no worse than the baseline's gate (passing questions ≥ 19 of 20, no
  new forbidden-tool call). The stricter graders (review 2026-12-07) apply.
- **Owner's local live check** (`LiveAgentCheckTest`, 5 questions through the real MCP server): all pass, run
  **against both editions**. *My call (builder check):* the live check gets a `-Deval.chatPath` switch
  (`/webapi/chat/spring` default, `/webapi/chat` for the SDK edition), so the SDK edition, whose `anthropic-java`
  version changes, is gated by the same five questions.
- Local smoke by the owner: sign-in, both chat editions, an admin event save, a photo upload, score history.

### Server cutover (each step with the owner's go-ahead)
1. Production database backup (as always; no schema change in this project).
2. Install the latest Tomcat 11.0.x in `/myApp/apache-tomcat-11.0.<n>` (official tarball, checksum verified);
   configure its `server.xml` with the same 8888 connector attributes; remove its sample webapps.
3. Copy the new WAR into the new Tomcat's `webapps/ROOT.war`.
4. Back up the systemd unit (`/etc/systemd/system/tomcat.service.<date>`); point `CATALINA_HOME`/`CATALINA_BASE`/
   `CATALINA_PID`/`ExecStart`/`ExecStop` at the new folder; `daemon-reload`; restart.
5. Verify: site 200, clean start in the journal, events API, sign-in, both chats (tools in the log line), an admin
   save, no password in logs.
6. **Rollback**: restore the backed-up unit, `daemon-reload`, restart: Tomcat 10.1 with its untouched `ROOT.war`.
   Tomcat 10.1 is kept until the owner says to remove it.
7. *My call (builder check):* everything that names the Tomcat folder follows the switch:
   - the `pgc-deploy-aws` skill reads the active folder from the systemd unit (`CATALINA_BASE`) instead of a
     hard-coded path, so routine deploys and a rollback both land in whichever Tomcat is running;
   - a logrotate rule for the new Tomcat's `catalina.out` (the 10.1 rule stays for its old logs);
   - the on-hold CloudWatch plan gets a note that its log paths moved.

### PGCRagLab (last step)
Same upgrade (Boot 4.1, Jackson 3, Spring AI 2.0.x, its PgVectorStore/Ollama/Anthropic/Voyage classes); gated by its
own tests and evals (retrieval scores unchanged; Stage 4 answer baseline gate); then re-export `club-rules.json` and
confirm PGCServer loads it (deploy only if the content changed).

## Left to the builder
Exact Tomcat 11.0.x patch version; the starters' exact Boot 4 names; how `SpringAiModels` maps onto the 2.x Anthropic
options; whether Spring AI 2 removes the need for any of our workarounds (thinking-block generations, MCP error
wrapping) — keep them unless a test shows them obsolete.

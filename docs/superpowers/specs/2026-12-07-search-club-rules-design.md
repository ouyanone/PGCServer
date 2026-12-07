# search_club_rules: agentic RAG in the Spring AI club assistant (design)

Date: 2026-12-07. RAG learning plan, Stage 6 (PGCRagLab/LEARNING-PLAN.md). Local only; nothing is deployed.

## Why
Learn agentic RAG: Claude decides when to search the club rule book, instead of every question retrieving
(Stages 3-5), and combines what it finds with live club data from the MCP tools in one answer.

## Goals
- A `search_club_rules` tool offered to Claude by `SpringAiChatAssistant`, beside the MCP tools.
- Done when, run locally, "How many 8421 points is a birdie worth, and how many birdies did I make this
  season?" is answered with one rules search plus one `get_player_score_history` call, citing the rules.

## Non-goals / anti-goals
- No PostgreSQL in PGCServer. No change to the classic `ChatAssistant`. No deploy.
- Production path (Stage 7, not now): copy the store file and add the Voyage key to
  `/etc/pgc/chatbot.properties`, back up, deploy with the owner's go-ahead.
- Anti-goal: production behaviour changes. With the feature unconfigured (as in production) the assistant must
  offer exactly the tools and prompt it offers today.
- Anti-goal: a rules-search failure ending the member's question. Voyage unreachable means the tool answers "rule search
  is unavailable" and Claude carries on.

## Changed test question
The plan's "who had the most birdies this season" needs one `get_player_score_history` call per member, far over
the 5-call limit. Replaced with "how many birdies did I make this season" (owner agreed 2026-12-06).

## Approaches
- **A (chosen by the owner):** the lab exports its chunks and vectors as a `SimpleVectorStore` JSON file;
  PGCServer loads it. No new database; the shape Stage 7 ships.
- **Embedding model: Voyage `voyage-4`** (owner's decision 2026-12-07, after signing up), not bge-m3 on Ollama:
  the server can't run Ollama, so the laptop setup now matches what production would run. Chosen by the Stage 6
  retrieval comparison (`PGCRagLab/.../Stage6VoyageCompareTest`, 48 chunks, 19 answerable questions):
  voyage-4 hit@1 95%, hit@3 100%, MRR 0.96; bge-m3 74% / 95% / 0.82; voyage-4-large 79% / 100% / 0.88;
  voyage-4-lite 74% / 100% / 0.84; voyage-multilingual-2 63% / 95% / 0.79. Two API calls per model; free tier.
- B: PGCServer reads the Stage 5 pgvector table. Rejected: adds PostgreSQL to PGCServer.
- (Not considered further: the tool on the MCP server. The plan puts it in PGCServer, and a local
  ToolCallback is the thing to learn.)

## Design
- **Lab export (PGCRagLab):** a test that embeds with voyage-4 and builds `Corpus.headingSections` for `team-play-rules.md` and
  `game-rules.md` only, and saves the store to `PGCRagLab/store/club-rules.json` (gitignored).
  *My call:* the admin manual is left out; it's for admins, not rules.
- **PGCServer dependencies:** `spring-ai-vector-store` only (version from the existing spring-ai-bom 1.1.8).
- **`VoyageEmbeddingModel`:** a Spring AI `EmbeddingModel` over `RestClient` (Spring AI 1.1.8 has no Voyage
  module), ported from the lab: `embed(String)` sends `input_type: query`, `embed(Document)` `document`;
  connect 10 s / read 10 s, no retry (the question deadline is 35 s); errors carry the HTTP status only.
- **Config:** `pgc.chat.rules.store-file` (unset by default = feature off) and `pgc.chat.rules.voyage-api-key`.
  Locally: the key from `VOYAGE_API_KEY`, the file path on the run command line. On the server (Stage 7, not
  now): both in `/etc/pgc/chatbot.properties`.
- **`ClubRulesSearch`** (springai package): loads the store at startup; `search(query)` returns the top 4 chunks
  as numbered text, each with its section breadcrumb.
- **`search_club_rules` ToolCallback:** input `{"query": string}`. Catches its own failures and returns
  "Rule search is unavailable right now." *Why:* the session's error processor decides by the last MCP HTTP
  status, which says nothing about Voyage.
- **Assistant:** when configured, the tool is appended to the offered callbacks, runs the same deadline check
  first, and counts toward the 5 tool calls. Members and admins both get it.
- **Prompt:** `ChatPrompt.system` gains a flag. When the tool is offered, one line: for the club's own rules
  (team play, High-Low, 8421, game rules), search with `search_club_rules`, answer from what it returns, and say
  the club rules don't cover it if nothing relevant comes back. Unchanged otherwise.

## Tests
- Unit: the tool returns numbered chunks from a store built with a fake embedding model; returns the
  "unavailable" text when embedding fails; `VoyageEmbeddingModel` against a local stub server (request shape,
  input types, an error message without the response body).
- Assistant, with the existing `FakeAnthropicServer`: Claude asks for `search_club_rules`, the result goes back,
  the answer is returned; unconfigured, the tool is not offered and the prompt is unchanged.
- Local try: PGCServer with the local profile and the store file, asked the test question in the chat UI
  (Spring AI edition, `/webapi/chat/spring`).

## Left to the builder
Branch name, class split, exact tool description wording.

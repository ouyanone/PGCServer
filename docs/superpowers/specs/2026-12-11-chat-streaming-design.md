# Streaming answers in the club assistant — design

Status: draft, awaiting the owner's approval. Date: 2026-12-11.

## 1. Why

Members wait 5-9 seconds looking at "thinking…" (production logs, four questions, December 2026). Nearly all of it
is Claude working; the lookups take about a second. The owner noticed the wait and asked for two things in order:
a speed fix (low effort and prompt caching, separate change), then streaming, so the remaining wait shows progress.

## 2. Goals

- The panel says what is happening ("Checking standings…") and shows the answer's text as Claude writes it.
- The finished answer is the same as without streaming, and is saved to history as today.
- Each question's log line records the time to the first text and the total time.

## 3. Non-goals

- The older chat (`/webapi/chat`): unchanged.
- A stop button, showing Claude's thinking, resuming a dropped connection, new tools.
- Changing any limit: 5 lookups (15 for admins), 35 s deadline, daily count, monthly budget.

## 4. Anti-goals (failure even if it "works")

- A question asked or charged twice. The panel never resends by itself: an admin's question may already have changed
  something.
- A half-written answer left on screen as if it were complete.
- An admin who already changed something being told to simply try again.
- A question, answer or token in the logs.

## 5. Approaches

The owner chose streaming from the brief, after the speed fix. How the server sends it:

| | How | Trade-off |
|---|---|---|
| **A (chosen; builder's call)** | Server-sent events over a POST, written on the request's own thread | Sign-in and session code unchanged; holds one thread per question, exactly as today |
| B | Spring's async `SseEmitter` or a reactive controller | Frees the thread, but sign-in state and token renewal must follow the work to other threads; no gain for a small club |
| C | WebSocket | Two-way, which is not needed; new nginx and sign-in handling |

## 6. What members see

```
You:  Where do I stand?
      thinking…                      <- sent at once
      Checking standings…            <- a lookup starts
      You're 7th with 120 po         <- text arrives
      You're 7th with 120 points.    <- finished, final formatting
```

- Status lines are fixed English phrases chosen by the server from the lookup's name, like the panel's other labels.
  An unknown lookup shows "Looking that up…"; admin changes show "Updating the club's records…".
- Text Claude writes *before* a lookup ("Let me check…") appears, then is replaced by the status line.
- The panel follows the text down, unless the member has scrolled up.

## 7. Server

- **New endpoint:** `POST /webapi/chat/spring/stream`, same JSON body, sign-in required by the existing
  `/webapi/chat/**` rule. `/webapi/chat/spring` stays, for the live check and as the code to return to.
- **Before anything is streamed:** the length, budget and daily-limit checks and the token renewal run first and
  answer with today's ordinary JSON replies and status codes. Renewal may write to the session, so it must come first.
- **Then** `text/event-stream`, with `Cache-Control: no-store` and `X-Accel-Buffering: no` (nginx then passes pieces
  straight through; no nginx change), flushed after every event:

| Event | Data | Panel does |
|---|---|---|
| `status` | `{"text":"Checking standings…"}` | clears any text so far, shows the status |
| `text` | `{"text":"You're 7th "}` | appends |
| `done` | same fields as today's reply (`answer`, `tools`) | replaces the text with the final answer |
| `refusal` | same fields as today's refusal (`refusal`, `message`) | clears the text, shows the message |

  Exactly one `done` or `refusal` ends every stream.
- **One loop, not two:** `SpringAiChatAssistant` keeps its single tool loop. A progress listener is added; with none,
  it calls Claude as today. With one, it uses Spring AI's `stream()`, passes on text as it arrives, and assembles the
  pieces into the same reply object the loop already handles (Spring AI's `MessageAggregator`). Limits, role rules,
  usage and the admin "stopped" message therefore stay in one place.
- **Time limits:** one Claude call still gets 20 s in total, including its stream, and the deadline is checked
  between calls.
- **Member closes the page or loses signal:** writing fails, the server ignores that, finishes, and saves the answer
  and cost, as today.

## 8. Panel

- Reads the stream with `fetch` (Angular 16's HttpClient cannot), including the session cookie, decoding UTF-8 across
  pieces so Chinese characters are never split.
- A plain JSON reply or a 401 is handled as today. The older chat keeps its current code.
- Re-renders the growing Markdown at most about ten times a second, through the same sanitised binding as today.
- **Stream ends without `done` or `refusal`:** the partial text is removed and the panel says: "The connection dropped
  before the answer finished. It may have been saved: reload the page before asking again."

## 9. Failures

| When | Member sees |
|---|---|
| Claude or the MCP server fails midway | text removed; today's "can't answer right now" message; question refunded |
| Same, for an admin who already changed something | today's "I stopped…" message listing what was done |
| MCP server rejects the token midway | today's "sign in again" message |
| Claude declines midway | text removed; "Sorry, I can't help with that one." |

## 10. Risk to settle first

Claude's thinking blocks must survive streaming and be sent back, signature included, after each lookup. Spring AI
2.0.3 appears to collect them, but that is unproven. The first task is a test against the fake Claude server plus one
real question with a lookup. If it fails and has no small fix, stop and tell the owner before building the rest.

## 11. Testing and release

- **Automated:** event order for a plain answer, one lookup and several; text before a lookup; every row of section 9;
  member and admin tool rules over the stream; disconnect still saves; nothing streamed before the checks; panel
  parsing with events and Chinese characters split across pieces.
- **Agent eval over the streaming path:** at least 19 of 20, as today (about $0.35).
- **Owner checks:** both chats locally, then on pgcgolf.club: the text must arrive gradually through nginx, on a phone
  too.
- **Release:** after the speed fix, as a normal WAR deploy. **Rollback:** the previous WAR.

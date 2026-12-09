# PGC Cup points: event types, multipliers, playoff and season reset (design)

Date: 2026-12-09. Owner's requirements and decisions from the conversation of 2026-12-09. Repos: PGCServer
(server, schema) and PGCUI (admin dialog, score history, badges).

## Why
The PGC Cup season ends with a playoff that must weigh more than a regular event, some games are just practice,
and each season must start from zero without losing last season's results. Today every finished event counts the
same (best 3 of 16 − rank), practice rounds can't be marked, and points never reset.

## How points work today (unchanged parts)
`PointsServiceImpl.calculateCurrentSeasonPoints()` (triggered only by `POST /webapi/admin/points/calculate`):
for each FINISHED/CLOSED event of the season containing today, players with a score > 0 are ranked by **gross**
score; countback on back nine, last six, last three, hole 18; still tied → share the higher place's points and the
next player skips places; points = max(0, 16 − rank), saved on `player_score.game_point`. Season total for each
**active** player = sum of their best 3 event points, written to `player.pgc_points`. Inactive players aren't touched.
All of this stays, except as changed below.

## Decisions (owner)
1. **Two new columns on `event`:** `event_type` and `point_multiple`.
2. **Event points = (16 − rank) × point_multiple**, same ranking, countback and tie rules.
3. **Types and default multipliers:** `REGULAR` 1, `PLAYOFF` 3, `PRACTICE` 0. The multiplier is editable per event
   (a regular event can be ×2; a playoff can be ×2 or ×4; a game can be ×0 to keep it out of the Cup).
4. **Season total before the playoff is finished:** best 3 of the multiplied points of the season's non-playoff
   events (a ×2 event takes part in the best-3 choice with its multiplied points).
5. **After the playoff is finished:** total = (best 3 of non-playoff events, as in 4) + playoff points. The playoff
   is never part of the best-3 choice. Owner's example: regular 16, 14, 12, 9 → 42; playoff 2nd ×3 = 45; total 87.
6. **Practice games** (`PRACTICE`): no Cup points (×0 by default), **never part of the PGC handicap calculation**,
   and **hidden from score history by default, shown with a toggle**.
7. **New season reset:** when the first event of a new season is marked STARTED, every player's PGC Cup points
   become 0.
8. **Last season's standings are saved** before the reset.
9. **Points recalculate automatically when an event becomes FINISHED** (same moment handicaps recalculate);
   the manual calculate endpoint stays for corrections.

## Proposals the owner didn't object to (marked as my calls)
- *My call:* the reset triggers on the first **non-practice** event of the season to be marked STARTED. A practice
  round before the season really starts doesn't wipe the standings.
- *My call:* admins set type and multiplier in the existing Add/Edit Event dialog; choosing a type fills in its
  default multiplier, which stays editable.
- *My call:* the club assistant's score-history tool uses the default (practice hidden), so "my birdies this
  season" counts Cup rounds only. No MCP server change.
- *My call:* the saved season standings are **recalculated from that season's events** at reset time (with these
  rules), not copied from `player.pgc_points`, so a forgotten calculation can't corrupt the record.
- *My call:* `point_multiple` is a whole number (`INT`, 0 or more). Event points stay integers.
- *My call (builder check):* **PRACTICE is always ×0.** The dialog locks the multiplier at 0 for Practice and the
  server rejects a non-zero multiplier on a PRACTICE event (HTTP 400). The owner defined practice as "not part of
  the PGC points system", so the type decides; the calculation can then filter by type safely.
- *My call (builder check):* **which season `pgc_points` holds.** The *active season* is the season of the latest
  first-STARTED non-practice event (the one that triggered the last reset); before any reset has ever run, the
  season containing today, as now. Only the active season's totals are written to `pgc_points`. Recalculating any
  other season (a late-finished event of last season, say) updates its events' `game_point` and **re-saves that
  season's `season_points` rows** (if it was saved), never `pgc_points`. The manual calculate endpoint
  recalculates the active season.
- *My call (builder check):* **both STARTED paths.** The reset, like the existing handicap snapshot, runs whether
  STARTED is set by Plan a Game's "Mark as STARTED" (status endpoint) or by the Edit dialog (event PUT). Today the
  Edit path skips the handicap snapshot; it gets it too (a fix of an existing gap).
- *My call (builder check):* **`season_points` holds what members saw:** active players only, ranked among
  active players, ties sharing a rank, players with points > 0. (Inactive players were never on the standings page.)
- *My call (builder check):* **changing a played event.** If an event that is already FINISHED or CLOSED has its
  type or multiplier changed (Edit dialog), its season's Cup points are recalculated (as above), and if the change
  moves it into or out of PRACTICE, the handicaps of that event's players are recalculated too.

## Goals / non-goals / anti-goals
- Goal: the decisions above, server and UI, deployed through `main` with the schema applied first.
- Non-goal: changing the ranking basis (gross stays), the 16-point scale, countback, or how handicaps are computed.
- Non-goal: MCP tools that create events (`admin_create_event`) learning the new fields; they get the defaults.
- Anti-goal: today's standings changing on deploy. Every existing event becomes `REGULAR` ×1, so a recalculation
  right after the deploy must give exactly the current `pgc_points`.
- Anti-goal: losing a season's results. The reset never runs without the ended season's standings saved first.
- Anti-goal: a reset running twice, or on a practice game.

## Approaches
- **Chosen:** extend the existing services in place: schema via a hand-applied SQL file in `ddl/` (as the chat
  tables were, 2026-11-16); points rules in `PointsServiceImpl`; reset hooked into the existing STARTED transition
  in `EventController.updateEventStatus` (which already snapshots handicaps); auto-recalculation hooked where
  handicaps already recalculate on becoming FINISHED.
- Rejected: identifying the playoff by multiplier alone (a ×3 regular event would wrongly skip best-3); a separate
  "season" job/scheduler for the reset (the STARTED transition is the moment the owner named); copying
  `pgc_points` into the season record (stale if nobody calculated).

## Design

### Schema (`ddl/pgc-cup-points.sql`, applied to production before the deploy)
- `ALTER TABLE event ADD COLUMN event_type VARCHAR(16) NOT NULL DEFAULT 'REGULAR'`,
  `ADD COLUMN point_multiple INT NOT NULL DEFAULT 1`. Existing rows get REGULAR ×1.
- `CREATE TABLE season_points (season_id, player_id, points INT, rank_no INT, saved_at, PRIMARY KEY(season_id,
  player_id))`, foreign keys to `season` and `player` like the other tables use.
- Rollback lines in the file: drop the two columns and the table (the old WAR ignores them).
- `Event` entity: `eventType` (default `"REGULAR"` in Java too, so JSON without the field — e.g. from
  `admin_create_event` — still saves a valid event) and `pointMultiple` (default 1). Unknown type values rejected
  with HTTP 400. A negative multiplier rejected with HTTP 400.

### Points (`PointsServiceImpl`)
- Event points = max(0, 16 − rank) × `point_multiple`, saved on `game_point` as now. A ×0 event saves 0.
- Season total per active player = best 3 of the points from the season's FINISHED/CLOSED events that are not
  PLAYOFF (PRACTICE events are included in the calculation but contribute 0; excluding them is equivalent and
  clearer — *builder's choice*), plus the points of the season's FINISHED/CLOSED PLAYOFF event(s).
- More than one playoff in a season: all their points are added (*my call*; the owner described one).
- A refactor so the same calculation can run for **any** season (needed by the reset), not only "the season
  containing today".

### Automatic recalculation
- When an event becomes FINISHED (both paths: the Edit dialog's PUT and the status endpoint, exactly where
  `recalculateHandicapsIfNowPlayed` runs), recalculate Cup points for that event's season.

### Handicaps (`HandicapServiceImpl`) and score history (`ScoreHistoryServiceImpl`)
- The played-rounds query (`PlayerScoreRepository.findHistoryForPlayer` and the handicap query) excludes
  `event_type = 'PRACTICE'` for handicaps, always.
- Score history: `GET /webapi/players/{id}/score-history?includePractice=false` (default false); the response
  marks each round's event type so the UI can label practice rounds.

### New-season reset (`EventController.updateEventStatus`, on → STARTED)
- On either STARTED path (status endpoint or event PUT), if the event is not PRACTICE, and no other
  non-practice event of the same season has ever been STARTED, FINISHED or CLOSED (i.e. this is the season's
  first), and the **previous** season has no rows in `season_points` yet:
  1. recalculate the previous season's standings with these rules and save them (points and rank, active
     players with points > 0, ranked among active players, ties sharing a rank) into `season_points`;
  2. set `pgc_points = 0` for every player (active and inactive).
  Both in one transaction. If there is no previous season, only step 2.
- "Previous season" = the season whose end date is the latest before this event's season starts.

### UI (PGCUI)
- Event dialog (`gamerecord/event-dialog`): Type select (Regular / Playoff / Practice) and Points multiplier
  number (0+); choosing a type fills the default; the field stays editable.
- Event lists (Game Management, Plan a Game): a small badge for non-regular events: "Playoff ×3", "Practice",
  and "×N" when a regular event isn't ×1.
- Score history page: a "Show practice games" toggle, off by default; practice rounds labelled.
- Standings page: unchanged in this round. A "past seasons" view of `season_points` is a later addition
  (*non-goal now*; the data is saved so it can be built any time).

### Tests (server)
- Points: multiplier applied; ties under a multiplier; PLAYOFF added on top of best 3 (owner's 42 + 45 = 87
  example); a ×2 regular event competing for best 3; ×0 and PRACTICE give 0; existing events (REGULAR ×1) give
  today's totals.
- Handicaps skip practice rounds; score history hides them by default and shows them with the flag.
- Reset: first non-practice STARTED of a season saves the previous season then zeroes, from both paths; second
  STARTED does nothing; practice STARTED does nothing; a season with no predecessor just zeroes; an already-saved
  previous season isn't overwritten by the reset.
- Active season: after a reset, finishing a late event of the previous season leaves `pgc_points` alone and
  re-saves that season's `season_points`; the manual endpoint recalculates the active season.
- PRACTICE with a multiplier above 0 → HTTP 400. Changing a finished event to PRACTICE recalculates points and
  its players' handicaps.
- Auto-recalculation on FINISHED from both paths.

### Rollout
Production backup → apply `ddl/pgc-cup-points.sql` (owner's go-ahead) → deploy from `main` (owner's go-ahead) →
press "calculate" once and confirm the standings are unchanged → set the playoff event's type when it's created.

## Left to the builder
Class and method names, the repository queries' exact form, the badge styling, the reset's log line, where the
`includePractice` flag is threaded in the UI service.

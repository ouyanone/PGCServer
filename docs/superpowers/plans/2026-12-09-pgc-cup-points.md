# PGC Cup Points (types, multipliers, playoff, season reset) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Events get a type (REGULAR / PLAYOFF / PRACTICE) and a points multiplier; Cup points use them (playoff
added on top of best 3, practice excluded from points, handicaps and default score history); each season starts
at 0 with last season's standings saved; points recalculate automatically when an event finishes.

**Architecture:** The ranking and season-total rules move into a pure `CupPointsCalculator` that `PointsServiceImpl`
feeds per season. An `EventLifecycleService` holds what happens on a status or type change (handicap snapshot, season
reset, automatic recalculation), called from both event-update paths in `EventController`. Schema change by a
hand-applied DDL file, as with the chat tables.

**Tech Stack:** Java 21, Spring Boot 3.5.16, Spring Data JPA, MySQL 8.4, JUnit 5 + Mockito; Angular 16 + Material
(PGCUI), Karma/Jasmine.

**Spec:** `PGCServer/docs/superpowers/specs/2026-12-09-pgc-cup-points-design.md`

## Global Constraints

- Branches `feature-cup-points` from `main` in **PGCServer** and **PGCUI**; local commits only; no push, deploy or
  production SQL (those come after, each with the owner's go-ahead).
- Types and defaults: `REGULAR` ×1, `PLAYOFF` ×3, `PRACTICE` ×0. `point_multiple` is an INT ≥ 0. PRACTICE with a
  multiplier other than 0 → HTTP 400; unknown type → HTTP 400; negative multiplier → HTTP 400.
- Event points = max(0, 16 − rank) × point_multiple; ranking by gross score with the existing countback (back 9,
  last 6, last 3, hole 18) and tie sharing, unchanged.
- Season total = best 3 of non-PLAYOFF, non-PRACTICE FINISHED/CLOSED event points + sum of FINISHED/CLOSED PLAYOFF
  event points. Owner's example: 16, 14, 12, 9 → 42; playoff 2nd ×3 = 45; total 87.
- Existing events become REGULAR ×1, and a recalculation right after must reproduce today's `pgc_points` exactly.
- Practice rounds: never in handicaps; hidden in score history unless `includePractice=true`.
- Reset runs once per season, on the first non-practice event of the season to become STARTED (either path):
  save the previous season's standings (active players, points > 0, ranked among active, ties share a rank) to
  `season_points`, then set every player's `pgc_points` to 0, in one transaction; skipped if that season is
  already saved; with no previous season, only zero.
- `pgc_points` holds only the active season (season of the latest season-opening non-practice event; before any,
  the season containing today). Recalculating another season updates its `game_point`s and, if saved, re-saves
  its `season_points`; never `pgc_points`.
- Build: `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home`, system `mvn`. Local MySQL
  `ouyan` / its password from `application-local.properties`, client `/usr/local/mysql/bin/mysql`.

## Review Focus

1. Deploying with existing data must not change any standings (REGULAR ×1 everywhere). (Task 2
   `regularTimesOne_matchesOldRules`, Task 7 local before/after comparison)
2. An event moved to STARTED twice, or a second event of the season started, must not reset again or overwrite
   the saved season. (Task 4 `secondStart_noReset`, `alreadySaved_notOverwritten`)
3. A late-finished event of last season after the reset must not overwrite the new season's `pgc_points`.
   (Task 3 `nonActiveSeason_doesNotTouchPgcPoints`)
4. An Edit-dialog save that changes nothing about status/type/multiplier must not trigger recalculations or a
   reset. (Task 4 `unchangedEdit_noHooks`)
5. A player with fewer than 3 regular events, or only a playoff, gets the right total (sum of what they have).
   (Task 2 `fewerThanThree_sumsWhatExists`, `playoffOnly_countsPlayoff`)

---

### Task 1: Schema, entity fields and validation

**Files:**
- Create: `src/main/resources/ddl/pgc-cup-points.sql`
- Create: `src/main/java/com/shiyuan/dao/entity/db/SeasonPoints.java`, `src/main/java/com/shiyuan/dao/repository/SeasonPointsRepository.java`
- Create: `src/main/java/com/shiyuan/service/EventTypes.java`
- Modify: `src/main/java/com/shiyuan/dao/entity/db/Event.java`
- Test: `src/test/java/com/shiyuan/service/EventTypesTest.java`

**Interfaces:**
- Produces: `Event.getEventType()/setEventType(String)` (field default `"REGULAR"`), `Event.getPointMultiple()/setPointMultiple(Integer)` (default 1);
  `EventTypes.REGULAR/PLAYOFF/PRACTICE` (String constants), `EventTypes.defaultMultiple(String type): int`,
  `EventTypes.validate(String type, Integer multiple)` throws `IllegalArgumentException` (message names the problem);
  `EventTypes.normalise(Event)` fills a null type with REGULAR and a null multiple with the type's default;
  `SeasonPoints(seasonId, playerId, points, rankNo, savedAt)` with composite id; `SeasonPointsRepository.findBySeasonId(Long)`,
  `existsBySeasonId(Long)`, `deleteBySeasonId(Long)`.
- DDL (idempotent where MySQL allows): `ALTER TABLE event ADD COLUMN event_type VARCHAR(16) NOT NULL DEFAULT 'REGULAR', ADD COLUMN point_multiple INT NOT NULL DEFAULT 1;`
  `CREATE TABLE IF NOT EXISTS season_points (season_id BIGINT NOT NULL, player_id BIGINT NOT NULL, points INT NOT NULL, rank_no INT NOT NULL, saved_at DATETIME(3) NOT NULL, PRIMARY KEY (season_id, player_id), FKs to season(id) and player(id))`;
  header comment like `chat.sql`; commented rollback lines.

- [ ] **Step 1: Failing tests** `EventTypesTest`: `defaults_are_1_3_0`; `practiceWithMultipleOne_rejected`;
  `unknownType_rejected`; `negativeMultiple_rejected`; `normalise_nullTypeBecomesRegularTimesOne`;
  `normalise_playoffWithoutMultipleGetsThree`.
- [ ] **Step 2: Run, expect FAIL.** `mvn -q test -Dtest=EventTypesTest`
- [ ] **Step 3: Implement** per Interfaces. Check the FK column types against the real `season`/`player` tables
  with `SHOW CREATE TABLE` on the local DB first.
- [ ] **Step 4: Run, expect PASS.** Apply the DDL to the **local** DB; `SELECT event_type, point_multiple, COUNT(*) FROM event GROUP BY 1,2` → only `REGULAR 1`.
- [ ] **Step 5: Commit** `feat(points): event type, point multiple and season_points schema`

### Task 2: `CupPointsCalculator` (pure rules)

**Files:**
- Create: `src/main/java/com/shiyuan/service/CupPointsCalculator.java`
- Test: `src/test/java/com/shiyuan/service/CupPointsCalculatorTest.java`

**Interfaces:**
- Produces: `record EventResult(Long eventId, String eventType, int pointMultiple, List<PlayerScore> scores)`;
  `static Map<Long, Integer> eventPoints(List<PlayerScore> scores, int multiple)` (playerId → points; ranking,
  countback and tie rules moved verbatim from `PointsServiceImpl.scoreComparator/isTied`);
  `static Map<Long, Integer> seasonTotals(List<EventResult> events)` (playerId → total per Global Constraints).

- [ ] **Step 1: Failing tests:** `regularTimesOne_matchesOldRules` (16/15/… with a countback tie and a full tie,
  same numbers the old code gives); `multiplierAppliesToSharedTies` (two tied 2nd ×3 → 45 each, next 4th → 39);
  `ownersExample_42plus45_is87`; `timesTwoRegular_competesForBestThree` (3rd at ×2 = 28 is picked over 12);
  `practiceAndTimesZero_giveZero`; `fewerThanThree_sumsWhatExists`; `playoffOnly_countsPlayoff`;
  `playoffNeverInBestThree` (playoff 48 plus regular 16,15,14,13 → 45 + 48 = 93).
- [ ] **Step 2: Run, expect FAIL.** `mvn -q test -Dtest=CupPointsCalculatorTest`
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** `feat(points): Cup points rules with multipliers and playoff`

### Task 3: `PointsServiceImpl` per season, active season, saved standings

**Files:**
- Modify: `src/main/java/com/shiyuan/service/PointsService.java`, `service/impl/PointsServiceImpl.java`,
  `dao/repository/EventRepository.java`, `dao/repository/PlayerRepository.java`
- Test: `src/test/java/com/shiyuan/service/impl/PointsServiceImplTest.java` (Mockito, like `HandicapServiceImplTest`)

**Interfaces:**
- Consumes: Task 1 entities/repository, Task 2 calculator.
- Produces: `PointsService.recalculateSeason(Long seasonId)`; `PointsService.activeSeasonId(): Long` (nullable);
  `PointsService.saveSeasonStandings(Long seasonId)` (recalculates that season and replaces its `season_points`
  rows); `calculateCurrentSeasonPoints()` now = `recalculateSeason(activeSeasonId())`.
  `EventRepository.findSeasonOpeners()` or equivalent query: non-practice events with status in
  STARTED/FINISHED/CLOSED, ordered by season start desc (builder's form).
- Rule in `recalculateSeason`: write each score's `game_point`; if seasonId == activeSeasonId → `updatePgcPoints`
  for every active player (0 when absent); else if `season_points` exists for it → `saveSeasonStandings`.

- [ ] **Step 1: Failing tests:** `activeSeason_writesPgcPointsForActivePlayers`; `nonActiveSeason_doesNotTouchPgcPoints`;
  `nonActiveSavedSeason_resavesStandings`; `saveSeasonStandings_activeOnly_sharedRanks_pointsAboveZero`;
  `activeSeason_isLatestOpenersSeason_elseToday`.
- [ ] **Step 2: Run, expect FAIL.** `mvn -q test -Dtest=PointsServiceImplTest`
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run, expect PASS**, plus `mvn -q test -Dtest='*Points*,*Event*'`.
- [ ] **Step 5: Commit** `feat(points): recalculate any season; keep pgc_points for the active season`

### Task 4: Event lifecycle: reset, automatic recalculation, both edit paths

**Files:**
- Create: `src/main/java/com/shiyuan/service/EventLifecycleService.java`
- Modify: `src/main/java/com/shiyuan/controller/EventController.java` (both `updateEvent` PUT and `updateEventStatus`;
  also `POST` create if it saves events: normalise + validate)
- Test: `src/test/java/com/shiyuan/service/EventLifecycleServiceTest.java`

**Interfaces:**
- Consumes: `PointsService` (Task 3), `HandicapService.recalculateForEvent(Long)`, `EventService.copyPgcHandicapToScores(Long)`,
  `EventTypes` (Task 1).
- Produces: `EventLifecycleService.afterChange(Event before, Event after)` (before = state read before saving;
  after = saved). It: on → STARTED: handicap snapshot, then season reset if this is the season's first
  non-practice event; on → FINISHED/CLOSED (from not played): handicaps for the event (skip PRACTICE) and
  `recalculateSeason`; on a played event whose type or multiplier changed: `recalculateSeason`, and if PRACTICE was
  entered or left, `handicapService.recalculateForEvent`. `resetIfSeasonOpener(Event)` is package-visible for tests.
- Controller: validate (400 via `IllegalArgumentException` → `ResponseEntity.badRequest()`), normalise, read
  `before`, save, call `afterChange`. The existing `recalculateHandicapsIfNowPlayed` and the STARTED snapshot move
  into the service.

- [ ] **Step 1: Failing tests:** `firstRegularStarted_savesPreviousThenZeroes` (order verified with `InOrder`);
  `firstStartedViaEditPath_alsoResets` (same call with before/after from a PUT); `secondStart_noReset`;
  `practiceStarted_noReset_noSnapshotChange`; `noPreviousSeason_onlyZeroes`; `alreadySaved_notOverwritten`;
  `finished_recalculatesHandicapsAndSeason`; `practiceFinished_skipsHandicaps_recalculatesSeason`;
  `playedEventMadePractice_recalculatesBoth`; `unchangedEdit_noHooks`.
- [ ] **Step 2: Run, expect FAIL.** `mvn -q test -Dtest=EventLifecycleServiceTest`
- [ ] **Step 3: Implement**; the reset runs in one `@Transactional` method.
- [ ] **Step 4: Run, expect PASS**, then the whole suite `mvn test` (expect only the known `contextLoads` error).
- [ ] **Step 5: Commit** `feat(points): season reset and automatic recalculation on event changes`

### Task 5: Practice out of handicaps; score-history toggle on the server

**Files:**
- Modify: `dao/repository/PlayerScoreRepository.java` (`findRecentDifferentials` excludes `ps.tee.event.eventType = 'PRACTICE'`;
  `findHistoryForPlayer` gains `includePractice`), `service/impl/ScoreHistoryServiceImpl.java`,
  `controller/PlayerController.java` (`?includePractice=false` default), the score-history DTO (adds `eventType` per round)
- Test: `ScoreHistoryServiceImplTest` (add), `HandicapServiceImplTest` (add)

- [ ] **Step 1: Failing tests:** `history_hidesPracticeByDefault`; `history_showsPracticeWhenAsked_withType`;
  `handicapQuery_excludesPractice` (assert the repository is called with the practice-excluding query; or a
  `@DataJpaTest` if the existing tests use one — builder's choice).
- [ ] **Step 2: Run, expect FAIL.** **Step 3: Implement.** **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** `feat(points): practice rounds out of handicaps; hidden in score history by default`

### Task 6: PGCUI: dialog fields, badges, practice toggle

**Files (PGCUI, branch `feature-cup-points`):**
- Modify: `src/app/component/gamerecord/event-dialog.component.{ts,html}`, `gamerecord.component.html`,
  `src/app/component/gameplan/gameplan.component.html`, `src/app/component/score-history/score-history.component.{ts,html}`,
  `src/app/services/player.service.ts` (`getScoreHistory(playerId, includePractice = false)`), the Event model type
  (adds `eventType?: string; pointMultiple?: number`)
- Test: `src/app/services/player.service.spec.ts` (add), `src/app/component/gamerecord/gamerecord.component.spec.ts` (add if it renders the dialog), new `event-dialog` spec if needed

**Interfaces:** labels: Type select "Regular" / "Playoff" / "Practice"; "Points multiplier" number input (min 0,
step 1; disabled and 0 for Practice); badge text "Playoff ×3", "Practice", "×N" for a regular event not ×1;
toggle "Show practice games".

- [ ] **Step 1: Failing tests:** `getScoreHistory_defaultsIncludePracticeFalse`, `getScoreHistory_passesTrue`;
  dialog: choosing Playoff sets 3, Practice sets 0 and disables the field, Regular sets 1; badge text helper.
- [ ] **Step 2: Run, expect FAIL.** `npx ng test --watch=false --browsers=ChromeHeadless`
- [ ] **Step 3: Implement.** **Step 4: Run, expect PASS**, and `npm run build` exits 0.
- [ ] **Step 5: Commit** (PGCUI) `feat(points): event type and multiplier in the event dialog; practice toggle`

### Task 7: Local end-to-end check and records

- [ ] **Step 1:** Before anything else on the local DB, save `SELECT id, pgc_points FROM player WHERE is_active=1`.
  After Tasks 1–5 and the DDL: run the local server, `POST /webapi/admin/points/calculate` (signed in as admin), and
  compare: **identical** (Review Focus 1).
- [ ] **Step 2:** In the local UI: create a practice event (multiplier locked 0), a ×2 regular event, and check the
  badges and the score-history toggle. Owner tries the dialog.
- [ ] **Step 3:** Append PROGRESS.md STEP78; record the production rollout steps (backup → DDL → deploy → calculate
  once and compare) for the owner's go-ahead.

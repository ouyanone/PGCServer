package com.shiyuan.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Date;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.jpa.repository.Modifying;

import com.shiyuan.dao.entity.db.Event;
import com.shiyuan.dao.entity.db.Season;
import com.shiyuan.dao.repository.EventRepository;
import com.shiyuan.dao.repository.PlayerRepository;
import com.shiyuan.dao.repository.SeasonPointsRepository;
import com.shiyuan.dao.repository.SeasonRepository;
import com.shiyuan.service.EventLifecycleService.Snapshot;

/**
 * What happens when an event's status, type, multiplier or season changes (design 2026-12-09, review fixes).
 * A new PGC Cup season starts when an event makes its season the newest season with a begun Cup event.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class EventLifecycleServiceTest {

    @Mock EventService eventService;
    @Mock HandicapService handicapService;
    @Mock PointsService pointsService;
    @Mock EventRepository eventRepository;
    @Mock SeasonRepository seasonRepository;
    @Mock SeasonPointsRepository seasonPointsRepository;
    @Mock PlayerRepository playerRepository;

    @InjectMocks EventLifecycleService lifecycle;

    static final long S2025 = 6L, S2026 = 7L, S2027 = 8L;

    static Season season(long id, int year) {
        Season s = new Season();
        s.setId(id);
        s.setStart(Date.valueOf(LocalDate.of(year, 1, 1)));
        return s;
    }

    static Event event(long id, long seasonId, int year, String type, int multiple, String status) {
        Event e = new Event();
        e.setId(id);
        e.setSeason(season(seasonId, year));
        e.setEventType(type);
        e.setPointMultiple(multiple);
        e.setStatus(status);
        return e;
    }

    static Event in2027(long id, String type, String status) {
        return event(id, S2027, 2027, type, "PRACTICE".equals(type) ? 0 : 1, status);
    }

    /** Before the change the newest begun season was {@code before}; after it, {@code after}. */
    private Snapshot newestBegun(String status, String type, Long before, Long after) {
        when(pointsService.latestBegunSeasonId()).thenReturn(after);
        return new Snapshot(status, type, "PRACTICE".equals(type) ? 0 : 1, before);
    }

    private void previousSeasonIs(Long id, boolean alreadySaved) {
        when(seasonRepository.findEndedBefore(any())).thenReturn(id == null ? List.of() : List.of(season(id, 2026)));
        if (id != null) {
            when(seasonPointsRepository.existsBySeasonId(id)).thenReturn(alreadySaved);
        }
    }

    // ── a new season starts ────────────────────────────────────────────────────

    @Test
    void firstRegularStarted_savesPreviousThenZeroes() {
        Event opener = in2027(100, "REGULAR", "STARTED");
        Snapshot before = newestBegun("INIT", "REGULAR", S2026, S2027);
        previousSeasonIs(S2026, false);

        lifecycle.afterChange(before, opener);

        InOrder order = inOrder(pointsService, playerRepository, eventService);
        order.verify(pointsService).saveSeasonStandings(S2026);
        order.verify(playerRepository).zeroAllPgcPoints();
        verify(eventService).copyPgcHandicapToScores(100L);
    }

    @Test
    void initStraightToFinished_firstOfNewSeason_resetsBeforeRecalculating() {
        Event opener = in2027(100, "REGULAR", "FINISHED");
        Snapshot before = newestBegun("INIT", "REGULAR", S2026, S2027);
        previousSeasonIs(S2026, false);

        lifecycle.afterChange(before, opener);

        InOrder order = inOrder(pointsService, playerRepository);
        order.verify(pointsService).saveSeasonStandings(S2026);
        order.verify(playerRepository).zeroAllPgcPoints();
        order.verify(pointsService).recalculateSeason(S2027);
    }

    @Test
    void startedEventMovedIntoNewSeason_resets() {
        // Planned under 2026 and started there; then the 2027 season is created and the event moved to it.
        Event moved = in2027(100, "REGULAR", "STARTED");
        Snapshot before = newestBegun("STARTED", "REGULAR", S2026, S2027);
        previousSeasonIs(S2026, false);
        lifecycle.afterChange(before, moved);
        verify(playerRepository).zeroAllPgcPoints();
        verify(eventService, never()).copyPgcHandicapToScores(anyLong()); // it was already STARTED
    }

    @Test
    void startedPracticeTurnedRegular_resets() {
        Event e = in2027(100, "REGULAR", "STARTED");
        Snapshot before = new Snapshot("STARTED", "PRACTICE", 0, S2026);
        when(pointsService.latestBegunSeasonId()).thenReturn(S2027);
        previousSeasonIs(S2026, false);
        lifecycle.afterChange(before, e);
        verify(playerRepository).zeroAllPgcPoints();
    }

    @Test
    void noPreviousSeason_onlyZeroes() {
        Event opener = in2027(100, "REGULAR", "STARTED");
        Snapshot before = newestBegun("INIT", "REGULAR", null, S2027);
        previousSeasonIs(null, false);
        lifecycle.afterChange(before, opener);
        verify(pointsService, never()).saveSeasonStandings(anyLong());
        verify(playerRepository).zeroAllPgcPoints();
    }

    // ── no reset ──────────────────────────────────────────────────────────────

    @Test
    void secondStart_noReset() {
        Event second = in2027(101, "REGULAR", "STARTED");
        Snapshot before = newestBegun("INIT", "REGULAR", S2027, S2027);
        previousSeasonIs(S2026, true);
        lifecycle.afterChange(before, second);
        verify(playerRepository, never()).zeroAllPgcPoints();
        verify(pointsService, never()).saveSeasonStandings(anyLong());
        verify(eventService).copyPgcHandicapToScores(101L);
    }

    @Test
    void practiceStarted_noReset_snapshotStillTaken() {
        Event practice = in2027(102, "PRACTICE", "STARTED");
        Snapshot before = newestBegun("INIT", "PRACTICE", S2026, S2026);
        lifecycle.afterChange(before, practice);
        verify(playerRepository, never()).zeroAllPgcPoints();
        verify(eventService).copyPgcHandicapToScores(102L);
    }

    @Test
    void olderSeasonOpener_doesNotReset() {
        // 2027 is under way; the first event of 2025 (a back-dated season) is started.
        Event old = event(200, S2025, 2025, "REGULAR", 1, "STARTED");
        Snapshot before = newestBegun("INIT", "REGULAR", S2027, S2027);
        previousSeasonIs(5L, false);
        lifecycle.afterChange(before, old);
        verify(playerRepository, never()).zeroAllPgcPoints();
        verify(pointsService, never()).saveSeasonStandings(anyLong());
    }

    @Test
    void alreadySaved_notOverwritten() {
        Event opener = in2027(100, "REGULAR", "STARTED");
        Snapshot before = newestBegun("INIT", "REGULAR", S2026, S2027);
        previousSeasonIs(S2026, true);
        lifecycle.afterChange(before, opener);
        verify(pointsService, never()).saveSeasonStandings(anyLong());
        verify(playerRepository, never()).zeroAllPgcPoints();
    }

    // ── finishing and editing played events ───────────────────────────────────

    @Test
    void finished_recalculatesHandicapsAndSeason() {
        Event e = in2027(100, "REGULAR", "FINISHED");
        lifecycle.afterChange(newestBegun("STARTED", "REGULAR", S2027, S2027), e);
        verify(handicapService).recalculateForEvent(100L);
        verify(pointsService).recalculateSeason(S2027);
    }

    @Test
    void finishedToClosed_doesNothing() {
        lifecycle.afterChange(newestBegun("FINISHED", "REGULAR", S2027, S2027), in2027(100, "REGULAR", "CLOSED"));
        verify(handicapService, never()).recalculateForEvent(anyLong());
        verify(pointsService, never()).recalculateSeason(anyLong());
    }

    @Test
    void practiceFinished_skipsHandicaps_recalculatesSeason() {
        lifecycle.afterChange(newestBegun("STARTED", "PRACTICE", S2027, S2027), in2027(102, "PRACTICE", "FINISHED"));
        verify(handicapService, never()).recalculateForEvent(anyLong());
        verify(pointsService).recalculateSeason(S2027);
    }

    /** Review finding (critical): points must be written after handicaps, or a stale pgc_points is flushed back. */
    @Test
    void playedEventMadePractice_handicapsBeforePoints() {
        Event e = in2027(100, "PRACTICE", "FINISHED");
        lifecycle.afterChange(new Snapshot("FINISHED", "REGULAR", 1, S2027), e);
        when(pointsService.latestBegunSeasonId()).thenReturn(S2027);
        InOrder order = inOrder(handicapService, pointsService);
        order.verify(handicapService).recalculateForEvent(100L);
        order.verify(pointsService).recalculateSeason(S2027);
    }

    @Test
    void playedEventMultiplierChanged_recalculatesPointsOnly() {
        Event e = event(100, S2027, 2027, "PLAYOFF", 4, "FINISHED");
        lifecycle.afterChange(new Snapshot("FINISHED", "PLAYOFF", 3, S2027), e);
        verify(pointsService).recalculateSeason(S2027);
        verify(handicapService, never()).recalculateForEvent(anyLong());
    }

    @Test
    void unchangedEdit_noHooks() {
        lifecycle.afterChange(newestBegun("FINISHED", "REGULAR", S2027, S2027), in2027(100, "REGULAR", "FINISHED"));
        lifecycle.afterChange(newestBegun("STARTED", "REGULAR", S2027, S2027), in2027(100, "REGULAR", "STARTED"));
        verify(handicapService, never()).recalculateForEvent(anyLong());
        verify(pointsService, never()).recalculateSeason(anyLong());
        verify(eventService, never()).copyPgcHandicapToScores(anyLong());
        verify(playerRepository, never()).zeroAllPgcPoints();
    }

    /** Review finding (critical): bulk point updates must not leave stale Player entities to be flushed back. */
    @Test
    void bulkPointUpdates_flushAndClearThePersistenceContext() throws Exception {
        for (String name : List.of("zeroAllPgcPoints", "updatePgcPoints")) {
            Modifying m = java.util.Arrays.stream(PlayerRepository.class.getMethods())
                    .filter(x -> x.getName().equals(name)).findFirst().orElseThrow()
                    .getAnnotation(Modifying.class);
            assertThat(m.clearAutomatically()).as(name + " clearAutomatically").isTrue();
            assertThat(m.flushAutomatically()).as(name + " flushAutomatically").isTrue();
        }
    }
}

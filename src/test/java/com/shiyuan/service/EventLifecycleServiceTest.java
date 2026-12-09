package com.shiyuan.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import com.shiyuan.dao.entity.db.Event;
import com.shiyuan.dao.entity.db.Season;
import com.shiyuan.dao.repository.EventRepository;
import com.shiyuan.dao.repository.PlayerRepository;
import com.shiyuan.dao.repository.SeasonPointsRepository;
import com.shiyuan.dao.repository.SeasonRepository;
import com.shiyuan.service.EventLifecycleService.Snapshot;

/** What happens when an event's status, type or multiplier changes (design 2026-12-09). */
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

    static final long SEASON_2027 = 8L, SEASON_2026 = 7L;

    static Season season(long id, LocalDate start) {
        Season s = new Season();
        s.setId(id);
        s.setStart(Date.valueOf(start));
        return s;
    }

    static Event event(long id, String type, int multiple, String status) {
        Event e = new Event();
        e.setId(id);
        e.setSeason(season(SEASON_2027, LocalDate.of(2027, 1, 1)));
        e.setEventType(type);
        e.setPointMultiple(multiple);
        e.setStatus(status);
        return e;
    }

    static Snapshot before(String status) {
        return new Snapshot(status, "REGULAR", 1);
    }

    /** The events of 2027 that have begun, as the repository would return them after the save. */
    private void begunThisSeason(Event... events) {
        when(eventRepository.findBySeasonIdAndStatusIn(eq(SEASON_2027), anyList()))
                .thenReturn(new ArrayList<>(List.of(events)));
    }

    private void previousSeasonIs(Long id, boolean alreadySaved) {
        when(seasonRepository.findEndedBefore(any())).thenReturn(
                id == null ? List.of() : List.of(season(id, LocalDate.of(2026, 1, 1))));
        if (id != null) {
            when(seasonPointsRepository.existsBySeasonId(id)).thenReturn(alreadySaved);
        }
    }

    @Test
    void firstRegularStarted_savesPreviousThenZeroes() {
        Event opener = event(100, "REGULAR", 1, "STARTED");
        begunThisSeason(opener);
        previousSeasonIs(SEASON_2026, false);

        lifecycle.afterChange(before("INIT"), opener);

        InOrder order = inOrder(eventService, pointsService, playerRepository);
        order.verify(eventService).copyPgcHandicapToScores(100L);
        order.verify(pointsService).saveSeasonStandings(SEASON_2026);
        order.verify(playerRepository).zeroAllPgcPoints();
    }

    @Test
    void firstStartedViaEditPath_alsoResets() {
        // The Edit dialog's PUT gives the same before/after pair as the status endpoint.
        Event opener = event(100, "REGULAR", 1, "STARTED");
        begunThisSeason(opener);
        previousSeasonIs(SEASON_2026, false);
        lifecycle.afterChange(new Snapshot("INIT", "REGULAR", 1), opener);
        verify(playerRepository).zeroAllPgcPoints();
        verify(eventService).copyPgcHandicapToScores(100L);
    }

    @Test
    void secondStart_noReset() {
        Event second = event(101, "REGULAR", 1, "STARTED");
        begunThisSeason(event(100, "REGULAR", 1, "FINISHED"), second);
        previousSeasonIs(SEASON_2026, false);
        lifecycle.afterChange(before("INIT"), second);
        verify(playerRepository, never()).zeroAllPgcPoints();
        verify(pointsService, never()).saveSeasonStandings(anyLong());
    }

    @Test
    void practiceStarted_noReset_snapshotStillTaken() {
        Event practice = event(102, "PRACTICE", 0, "STARTED");
        begunThisSeason(practice);
        previousSeasonIs(SEASON_2026, false);
        lifecycle.afterChange(new Snapshot("INIT", "PRACTICE", 0), practice);
        verify(playerRepository, never()).zeroAllPgcPoints();
        verify(eventService).copyPgcHandicapToScores(102L);
    }

    @Test
    void practiceBeforeOpener_doesNotCountAsBegun() {
        Event opener = event(100, "REGULAR", 1, "STARTED");
        begunThisSeason(event(102, "PRACTICE", 0, "FINISHED"), opener);
        previousSeasonIs(SEASON_2026, false);
        lifecycle.afterChange(before("INIT"), opener);
        verify(playerRepository).zeroAllPgcPoints();
    }

    @Test
    void noPreviousSeason_onlyZeroes() {
        Event opener = event(100, "REGULAR", 1, "STARTED");
        begunThisSeason(opener);
        previousSeasonIs(null, false);
        lifecycle.afterChange(before("INIT"), opener);
        verify(pointsService, never()).saveSeasonStandings(anyLong());
        verify(playerRepository).zeroAllPgcPoints();
    }

    @Test
    void alreadySaved_notOverwritten() {
        Event opener = event(100, "REGULAR", 1, "STARTED");
        begunThisSeason(opener);
        previousSeasonIs(SEASON_2026, true);
        lifecycle.afterChange(before("INIT"), opener);
        verify(pointsService, never()).saveSeasonStandings(anyLong());
        verify(playerRepository, never()).zeroAllPgcPoints();
    }

    @Test
    void finished_recalculatesHandicapsAndSeason() {
        Event e = event(100, "REGULAR", 1, "FINISHED");
        lifecycle.afterChange(before("STARTED"), e);
        verify(handicapService).recalculateForEvent(100L);
        verify(pointsService).recalculateSeason(SEASON_2027);
    }

    @Test
    void finishedToClosed_doesNothing() {
        lifecycle.afterChange(new Snapshot("FINISHED", "REGULAR", 1), event(100, "REGULAR", 1, "CLOSED"));
        verify(handicapService, never()).recalculateForEvent(anyLong());
        verify(pointsService, never()).recalculateSeason(anyLong());
    }

    @Test
    void practiceFinished_skipsHandicaps_recalculatesSeason() {
        Event e = event(102, "PRACTICE", 0, "FINISHED");
        lifecycle.afterChange(new Snapshot("STARTED", "PRACTICE", 0), e);
        verify(handicapService, never()).recalculateForEvent(anyLong());
        verify(pointsService).recalculateSeason(SEASON_2027);
    }

    @Test
    void playedEventMadePractice_recalculatesBoth() {
        Event e = event(100, "PRACTICE", 0, "FINISHED");
        lifecycle.afterChange(new Snapshot("FINISHED", "REGULAR", 1), e);
        verify(pointsService).recalculateSeason(SEASON_2027);
        verify(handicapService).recalculateForEvent(100L);
    }

    @Test
    void playedEventMultiplierChanged_recalculatesPointsOnly() {
        Event e = event(100, "PLAYOFF", 4, "FINISHED");
        lifecycle.afterChange(new Snapshot("FINISHED", "PLAYOFF", 3), e);
        verify(pointsService).recalculateSeason(SEASON_2027);
        verify(handicapService, never()).recalculateForEvent(anyLong());
    }

    @Test
    void unchangedEdit_noHooks() {
        lifecycle.afterChange(new Snapshot("FINISHED", "REGULAR", 1), event(100, "REGULAR", 1, "FINISHED"));
        lifecycle.afterChange(new Snapshot("STARTED", "REGULAR", 1), event(100, "REGULAR", 1, "STARTED"));
        verify(handicapService, never()).recalculateForEvent(anyLong());
        verify(pointsService, never()).recalculateSeason(anyLong());
        verify(eventService, never()).copyPgcHandicapToScores(anyLong());
        verify(playerRepository, never()).zeroAllPgcPoints();
    }
}

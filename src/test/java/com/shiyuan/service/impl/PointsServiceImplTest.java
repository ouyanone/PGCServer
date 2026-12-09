package com.shiyuan.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import com.shiyuan.dao.entity.db.Event;
import com.shiyuan.dao.entity.db.Player;
import com.shiyuan.dao.entity.db.PlayerScore;
import com.shiyuan.dao.entity.db.Season;
import com.shiyuan.dao.entity.db.SeasonPoints;
import com.shiyuan.dao.repository.EventRepository;
import com.shiyuan.dao.repository.PlayerRepository;
import com.shiyuan.dao.repository.PlayerScoreRepository;
import com.shiyuan.dao.repository.RewardRepository;
import com.shiyuan.dao.repository.SeasonPointsRepository;
import com.shiyuan.dao.repository.SeasonRepository;

/** Per-season recalculation, the active season, and saved season standings (design 2026-12-09). */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PointsServiceImplTest {

    @Mock EventRepository eventRepository;
    @Mock PlayerScoreRepository playerScoreRepository;
    @Mock PlayerRepository playerRepository;
    @Mock SeasonRepository seasonRepository;
    @Mock RewardRepository rewardRepository;
    @Mock SeasonPointsRepository seasonPointsRepository;

    @InjectMocks PointsServiceImpl service;

    static Season season(long id) {
        Season s = new Season();
        s.setId(id);
        return s;
    }

    static Event event(long id, long seasonId, String type, int multiple, String status) {
        Event e = new Event();
        e.setId(id);
        e.setSeason(season(seasonId));
        e.setEventType(type);
        e.setPointMultiple(multiple);
        e.setStatus(status);
        return e;
    }

    static Player player(long id, boolean active) {
        Player p = new Player();
        p.setId(id);
        p.setIsActive(active);
        return p;
    }

    static PlayerScore score(long playerId, int gross) {
        PlayerScore ps = new PlayerScore();
        ps.setPlayer(player(playerId, true));
        ps.setScore(gross);
        return ps;
    }

    /** Season 5 is active (its regular event was started); season 4 is the one before. */
    private void activeSeasonIs(long seasonId) {
        when(eventRepository.findCupEventsNewestSeasonFirst(anyList()))
                .thenReturn(List.of(event(50, seasonId, "REGULAR", 1, "STARTED")));
    }

    private void finishedEvent(long seasonId, Event e, List<PlayerScore> scores) {
        when(eventRepository.findBySeasonIdAndStatusIn(eq(seasonId), anyList())).thenReturn(new ArrayList<>(List.of(e)));
        when(playerScoreRepository.getPlayerScoreForEvent(e.getId())).thenReturn(scores);
    }

    @Test
    void activeSeason_writesPgcPointsForActivePlayers() {
        activeSeasonIs(5);
        finishedEvent(5, event(51, 5, "REGULAR", 1, "FINISHED"), List.of(score(1, 80), score(2, 82)));
        when(playerRepository.findByIsActiveTrueOrderByPgcPointsDesc())
                .thenReturn(List.of(player(1, true), player(2, true), player(3, true)));

        service.recalculateSeason(5L);

        verify(playerRepository).updatePgcPoints(1L, 16);
        verify(playerRepository).updatePgcPoints(2L, 15);
        verify(playerRepository).updatePgcPoints(3L, 0);
    }

    @Test
    void multiplierReachesGamePoint() {
        activeSeasonIs(5);
        PlayerScore winner = score(1, 80);
        finishedEvent(5, event(51, 5, "PLAYOFF", 3, "FINISHED"), List.of(winner));
        service.recalculateSeason(5L);
        assertThat(winner.getGamePoint()).isEqualTo(48);
    }

    @Test
    void nonActiveSeason_doesNotTouchPgcPoints() {
        activeSeasonIs(5);
        finishedEvent(4, event(41, 4, "REGULAR", 1, "FINISHED"), List.of(score(1, 80)));
        when(seasonPointsRepository.existsBySeasonId(4L)).thenReturn(false);

        service.recalculateSeason(4L);

        verify(playerRepository, never()).updatePgcPoints(anyLong(), anyInt());
        verify(seasonPointsRepository, never()).saveAll(any());
    }

    @Test
    void nonActiveSavedSeason_resavesStandings() {
        activeSeasonIs(5);
        finishedEvent(4, event(41, 4, "REGULAR", 1, "FINISHED"), List.of(score(1, 80)));
        when(seasonPointsRepository.existsBySeasonId(4L)).thenReturn(true);
        when(playerRepository.findByIsActiveTrueOrderByPgcPointsDesc()).thenReturn(List.of(player(1, true)));

        service.recalculateSeason(4L);

        verify(seasonPointsRepository).deleteBySeasonId(4L);
        verify(seasonPointsRepository).saveAll(any());
        verify(playerRepository, never()).updatePgcPoints(anyLong(), anyInt());
    }

    @Test
    @SuppressWarnings("unchecked")
    void saveSeasonStandings_activeOnly_sharedRanks_pointsAboveZero() {
        activeSeasonIs(5);
        // 1 and 2 tie for first (16 each); 3 third (14); 4 inactive (13); 5 active but didn't play.
        finishedEvent(4, event(41, 4, "REGULAR", 1, "FINISHED"),
                List.of(score(1, 80), score(2, 80), score(3, 81), score(4, 82)));
        when(playerRepository.findByIsActiveTrueOrderByPgcPointsDesc())
                .thenReturn(List.of(player(1, true), player(2, true), player(3, true), player(5, true)));

        service.saveSeasonStandings(4L);

        ArgumentCaptor<List<SeasonPoints>> saved = ArgumentCaptor.forClass(List.class);
        verify(seasonPointsRepository).saveAll(saved.capture());
        assertThat(saved.getValue()).extracting(SeasonPoints::getPlayerId, SeasonPoints::getPoints, SeasonPoints::getRankNo)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(1L, 16, 1),
                        org.assertj.core.groups.Tuple.tuple(2L, 16, 1),
                        org.assertj.core.groups.Tuple.tuple(3L, 14, 3));
        assertThat(saved.getValue()).allSatisfy(sp -> assertThat(sp.getSeasonId()).isEqualTo(4L));
    }

    @Test
    void activeSeason_isLatestOpenersSeason_elseToday() {
        activeSeasonIs(5);
        assertThat(service.activeSeasonId()).isEqualTo(5L);

        when(eventRepository.findCupEventsNewestSeasonFirst(anyList())).thenReturn(List.of());
        when(seasonRepository.findCurrentSeason(any())).thenReturn(season(7));
        assertThat(service.activeSeasonId()).isEqualTo(7L);
    }

    @Test
    void calculateCurrentSeasonPoints_usesActiveSeason() {
        activeSeasonIs(5);
        finishedEvent(5, event(51, 5, "REGULAR", 1, "FINISHED"), List.of(score(1, 80)));
        when(playerRepository.findByIsActiveTrueOrderByPgcPointsDesc()).thenReturn(List.of(player(1, true)));
        service.calculateCurrentSeasonPoints();
        verify(playerRepository).updatePgcPoints(1L, 16);
    }
}

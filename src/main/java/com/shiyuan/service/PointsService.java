package com.shiyuan.service;

import com.shiyuan.dao.entity.db.Player;
import com.shiyuan.dto.EventScoreDetail;
import java.util.List;

public interface PointsService {
    /** Recalculates the active season (see {@link #activeSeasonId()}). */
    void calculateCurrentSeasonPoints();

    /**
     * Recalculates one season: every finished event's points, then the totals. Only the active season's totals
     * go to players' pgc_points; another season's totals re-save its saved standings, if it has any.
     */
    void recalculateSeason(Long seasonId);

    /** The season whose first Cup event was started most recently; before any, the season containing today. */
    Long activeSeasonId();

    /** The newest season (by start date) with a non-practice event STARTED, FINISHED or CLOSED; null if none. */
    Long latestBegunSeasonId();

    /** Recalculates a season and replaces its saved standings (active players with points, ranks shared on ties). */
    void saveSeasonStandings(Long seasonId);
    List<Player> getStandings();
    List<EventScoreDetail> getCurrentSeasonGameScores();
    EventScoreDetail getEventScoreDetail(Long eventId);
    List<EventScoreDetail> getTournamentScoreDetails(Long tournamentId);
}

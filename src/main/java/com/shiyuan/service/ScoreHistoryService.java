package com.shiyuan.service;

import com.shiyuan.dto.PlayerScoreHistory;

/** Assembles one player's full round history for the public score-history page (STEP45). */
public interface ScoreHistoryService {

    /** Practice rounds hidden (the default view, and the club assistant's). */
    PlayerScoreHistory getHistory(Long playerId);

    /** @param includePractice also list rounds from PRACTICE events */
    PlayerScoreHistory getHistory(Long playerId, boolean includePractice);
}

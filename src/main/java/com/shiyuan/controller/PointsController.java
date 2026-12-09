package com.shiyuan.controller;

import com.shiyuan.dao.entity.db.Player;
import com.shiyuan.dto.EventScoreDetail;
import com.shiyuan.service.PointsService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
public class PointsController {

    @Autowired
    private PointsService pointsService;

    @PostMapping("/webapi/admin/points/calculate")
    public ResponseEntity<Map<String, String>> calculatePoints() {
        pointsService.calculateCurrentSeasonPoints();
        return ResponseEntity.ok(Map.of("message", "Points calculated successfully"));
    }

    /**
     * Saves (or re-saves) one season's final standings into season_points. Normally done automatically when the
     * next season begins; this is the admin's way to recover if that ever failed (review finding, 2026-12-09).
     */
    @PostMapping("/webapi/admin/points/seasons/{seasonId}/standings")
    public ResponseEntity<Void> saveSeasonStandings(@PathVariable Long seasonId) {
        pointsService.saveSeasonStandings(seasonId);
        return ResponseEntity.ok().build();
    }

    @GetMapping("/webapi/points/standings")
    public ResponseEntity<List<Player>> getStandings() {
        return ResponseEntity.ok(pointsService.getStandings());
    }

    @GetMapping("/webapi/points/game-scores")
    public ResponseEntity<List<EventScoreDetail>> getGameScores() {
        return ResponseEntity.ok(pointsService.getCurrentSeasonGameScores());
    }

    @GetMapping("/webapi/points/game-scores/event/{eventId}")
    public ResponseEntity<EventScoreDetail> getEventScoreDetail(@PathVariable Long eventId) {
        EventScoreDetail detail = pointsService.getEventScoreDetail(eventId);
        if (detail == null) return ResponseEntity.notFound().build();
        return ResponseEntity.ok(detail);
    }

    @GetMapping("/webapi/points/game-scores/tournament/{tournamentId}")
    public ResponseEntity<List<EventScoreDetail>> getTournamentScoreDetails(@PathVariable Long tournamentId) {
        return ResponseEntity.ok(pointsService.getTournamentScoreDetails(tournamentId));
    }
}

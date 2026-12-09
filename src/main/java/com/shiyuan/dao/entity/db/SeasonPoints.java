package com.shiyuan.dao.entity.db;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

/** A season's final PGC Cup standings, saved when the next season starts (design 2026-12-09). */
@Entity
@Table(name = "season_points")
@IdClass(SeasonPoints.Key.class)
public class SeasonPoints {

    @Id
    @Column(name = "season_id")
    private Long seasonId;

    @Id
    @Column(name = "player_id")
    private Long playerId;

    @Column(name = "points", nullable = false)
    private int points;

    @Column(name = "rank_no", nullable = false)
    private int rankNo;

    @Column(name = "saved_at", nullable = false)
    private LocalDateTime savedAt;

    public SeasonPoints() {
    }

    public SeasonPoints(Long seasonId, Long playerId, int points, int rankNo, LocalDateTime savedAt) {
        this.seasonId = seasonId;
        this.playerId = playerId;
        this.points = points;
        this.rankNo = rankNo;
        this.savedAt = savedAt;
    }

    public Long getSeasonId() { return seasonId; }
    public Long getPlayerId() { return playerId; }
    public int getPoints() { return points; }
    public int getRankNo() { return rankNo; }
    public LocalDateTime getSavedAt() { return savedAt; }

    public static class Key implements Serializable {
        private Long seasonId;
        private Long playerId;

        public Key() {
        }

        public Key(Long seasonId, Long playerId) {
            this.seasonId = seasonId;
            this.playerId = playerId;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && Objects.equals(seasonId, k.seasonId) && Objects.equals(playerId, k.playerId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(seasonId, playerId);
        }
    }
}

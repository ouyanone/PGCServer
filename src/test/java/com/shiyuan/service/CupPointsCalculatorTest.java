package com.shiyuan.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.shiyuan.dao.entity.db.Player;
import com.shiyuan.dao.entity.db.PlayerScore;
import com.shiyuan.service.CupPointsCalculator.EventResult;

class CupPointsCalculatorTest {

    /** A score: gross total, and the back nine as nine holes all equal to {@code backHole} (countback). */
    static PlayerScore score(long playerId, int gross, int backHole) {
        Player p = new Player();
        p.setId(playerId);
        PlayerScore ps = new PlayerScore();
        ps.setPlayer(p);
        ps.setScore(gross);
        ps.setHole10(backHole); ps.setHole11(backHole); ps.setHole12(backHole);
        ps.setHole13(backHole); ps.setHole14(backHole); ps.setHole15(backHole);
        ps.setHole16(backHole); ps.setHole17(backHole); ps.setHole18(backHole);
        return ps;
    }

    /** Players 1..n finishing in that order, clear of each other (no ties). */
    static List<PlayerScore> finishingOrder(long... playerIds) {
        List<PlayerScore> scores = new ArrayList<>();
        for (int i = 0; i < playerIds.length; i++) {
            scores.add(score(playerIds[i], 80 + i, 4));
        }
        return scores;
    }

    /** A field where {@code playerId} finishes at {@code place} (1-based) among other players 900+. */
    static List<PlayerScore> placed(long playerId, int place) {
        List<PlayerScore> scores = new ArrayList<>();
        for (int i = 1; i <= Math.max(place, 3); i++) {
            scores.add(score(i == place ? playerId : 900 + i, 80 + i, 4));
        }
        return scores;
    }

    @Test
    void regularTimesOne_matchesOldRules() {
        // A 80; B and C 82 but B better on the back nine; D and E identical 85 (full tie); F 90.
        List<PlayerScore> scores = List.of(score(1, 80, 4), score(2, 82, 4), score(3, 82, 5),
                score(4, 85, 4), score(5, 85, 4), score(6, 90, 4), score(7, 0, 0));
        Map<Long, Integer> pts = CupPointsCalculator.eventPoints(scores, 1);
        assertThat(pts).containsEntry(1L, 16).containsEntry(2L, 15).containsEntry(3L, 14)
                .containsEntry(4L, 13).containsEntry(5L, 13).containsEntry(6L, 11)
                .doesNotContainKey(7L); // no gross score: not ranked
    }

    @Test
    void multiplierAppliesToSharedTies() {
        List<PlayerScore> scores = List.of(score(1, 80, 4), score(2, 82, 4), score(3, 82, 4), score(4, 84, 4));
        Map<Long, Integer> pts = CupPointsCalculator.eventPoints(scores, 3);
        assertThat(pts).containsEntry(1L, 48).containsEntry(2L, 45).containsEntry(3L, 45).containsEntry(4L, 39);
    }

    @Test
    void ownersExample_42plus45_is87() {
        List<EventResult> events = List.of(
                new EventResult(1L, EventTypes.REGULAR, 1, placed(7, 1)),   // 16
                new EventResult(2L, EventTypes.REGULAR, 1, placed(7, 3)),   // 14
                new EventResult(3L, EventTypes.REGULAR, 1, placed(7, 5)),   // 12
                new EventResult(4L, EventTypes.REGULAR, 1, placed(7, 8)),   // 9
                new EventResult(5L, EventTypes.PLAYOFF, 3, placed(7, 2)));  // 15 x 3 = 45
        assertThat(CupPointsCalculator.seasonTotals(events)).containsEntry(7L, 87);
    }

    @Test
    void timesTwoRegular_competesForBestThree() {
        List<EventResult> events = List.of(
                new EventResult(1L, EventTypes.REGULAR, 1, placed(7, 1)),   // 16
                new EventResult(2L, EventTypes.REGULAR, 1, placed(7, 2)),   // 15
                new EventResult(3L, EventTypes.REGULAR, 1, placed(7, 5)),   // 12
                new EventResult(4L, EventTypes.REGULAR, 2, placed(7, 3)));  // 14 x 2 = 28
        assertThat(CupPointsCalculator.seasonTotals(events)).containsEntry(7L, 28 + 16 + 15);
    }

    @Test
    void practiceAndTimesZero_giveZero() {
        assertThat(CupPointsCalculator.eventPoints(finishingOrder(1, 2), 0)).containsEntry(1L, 0).containsEntry(2L, 0);
        List<EventResult> events = List.of(
                new EventResult(1L, EventTypes.PRACTICE, 0, placed(7, 1)),
                new EventResult(2L, EventTypes.REGULAR, 0, placed(7, 1)));
        assertThat(CupPointsCalculator.seasonTotals(events).getOrDefault(7L, 0)).isZero();
    }

    @Test
    void fewerThanThree_sumsWhatExists() {
        List<EventResult> events = List.of(
                new EventResult(1L, EventTypes.REGULAR, 1, placed(7, 1)),
                new EventResult(2L, EventTypes.REGULAR, 1, placed(7, 4)));
        assertThat(CupPointsCalculator.seasonTotals(events)).containsEntry(7L, 16 + 13);
    }

    @Test
    void playoffOnly_countsPlayoff() {
        List<EventResult> events = List.of(new EventResult(1L, EventTypes.PLAYOFF, 3, placed(7, 1)));
        assertThat(CupPointsCalculator.seasonTotals(events)).containsEntry(7L, 48);
    }

    @Test
    void playoffNeverInBestThree() {
        List<EventResult> events = List.of(
                new EventResult(1L, EventTypes.REGULAR, 1, placed(7, 1)),   // 16
                new EventResult(2L, EventTypes.REGULAR, 1, placed(7, 2)),   // 15
                new EventResult(3L, EventTypes.REGULAR, 1, placed(7, 3)),   // 14
                new EventResult(4L, EventTypes.REGULAR, 1, placed(7, 4)),   // 13: fourth best, dropped
                new EventResult(5L, EventTypes.PLAYOFF, 3, placed(7, 1)));  // 48
        assertThat(CupPointsCalculator.seasonTotals(events)).containsEntry(7L, 16 + 15 + 14 + 48);
    }
}

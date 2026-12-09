package com.shiyuan.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.shiyuan.dao.entity.db.PlayerScore;

/**
 * The PGC Cup points rules, with no database (design 2026-12-09).
 *
 * <p>Per event: players with a gross score are ranked lowest first; countback on the back nine, last six, last three,
 * then hole 18; players still tied share the higher place's points and the next player skips the places used.
 * Points = max(0, 16 - rank) x the event's multiplier.
 *
 * <p>Per season: the best 3 results from REGULAR events, plus every PLAYOFF event's points (never part of the best 3).
 * PRACTICE events give no points.
 */
public final class CupPointsCalculator {

    /** One finished event of a season: its type, multiplier and scores. */
    public record EventResult(Long eventId, String eventType, int pointMultiple, List<PlayerScore> scores) {}

    static final int BEST_OF = 3;

    private CupPointsCalculator() {
    }

    /** playerId to points for one event, in finishing order. Scores without a gross score are not ranked. */
    public static Map<Long, Integer> eventPoints(List<PlayerScore> scores, int multiple) {
        List<PlayerScore> valid = scores.stream()
                .filter(s -> s.getScore() != null && s.getScore() > 0)
                .sorted(scoreComparator())
                .toList();
        Map<Long, Integer> points = new LinkedHashMap<>();
        int rank = 0;
        for (int i = 0; i < valid.size(); i++) {
            if (i > 0 && !isTied(valid.get(i - 1), valid.get(i))) {
                rank = i;
            }
            points.put(valid.get(i).getPlayer().getId(), Math.max(0, 16 - rank) * multiple);
        }
        return points;
    }

    /** playerId to season total: best 3 REGULAR results plus all PLAYOFF points. */
    public static Map<Long, Integer> seasonTotals(List<EventResult> events) {
        Map<Long, List<Integer>> regular = new HashMap<>();
        Map<Long, Integer> playoff = new HashMap<>();
        for (EventResult e : events) {
            if (EventTypes.PRACTICE.equals(e.eventType())) {
                continue;
            }
            Map<Long, Integer> pts = eventPoints(e.scores(), e.pointMultiple());
            if (EventTypes.PLAYOFF.equals(e.eventType())) {
                pts.forEach((player, p) -> playoff.merge(player, p, Integer::sum));
            } else {
                pts.forEach((player, p) -> regular.computeIfAbsent(player, k -> new ArrayList<>()).add(p));
            }
        }
        Map<Long, Integer> totals = new HashMap<>();
        regular.forEach((player, list) -> totals.put(player, list.stream()
                .sorted(Comparator.reverseOrder()).limit(BEST_OF).mapToInt(Integer::intValue).sum()));
        playoff.forEach((player, p) -> totals.merge(player, p, Integer::sum));
        return totals;
    }

    static Comparator<PlayerScore> scoreComparator() {
        return Comparator
                .comparingInt((PlayerScore ps) -> ps.getScore())
                .thenComparingInt(ps -> holeSum(ps.getHole10(), ps.getHole11(), ps.getHole12(),
                        ps.getHole13(), ps.getHole14(), ps.getHole15(),
                        ps.getHole16(), ps.getHole17(), ps.getHole18()))
                .thenComparingInt(ps -> holeSum(ps.getHole13(), ps.getHole14(), ps.getHole15(),
                        ps.getHole16(), ps.getHole17(), ps.getHole18()))
                .thenComparingInt(ps -> holeSum(ps.getHole16(), ps.getHole17(), ps.getHole18()))
                .thenComparingInt(ps -> ps.getHole18() != null ? ps.getHole18() : 0);
    }

    static boolean isTied(PlayerScore a, PlayerScore b) {
        return scoreComparator().compare(a, b) == 0;
    }

    private static int holeSum(Integer... vals) {
        int sum = 0;
        for (Integer v : vals) {
            if (v != null) {
                sum += v;
            }
        }
        return sum;
    }
}

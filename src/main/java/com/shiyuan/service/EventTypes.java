package com.shiyuan.service;

import java.util.Locale;
import java.util.Map;

import com.shiyuan.dao.entity.db.Event;

/**
 * Event types for PGC Cup points and their default multipliers (design 2026-12-09):
 * REGULAR x1 (best 3 count), PLAYOFF x3 (added on top of the best 3), PRACTICE x0 (no points, no handicap,
 * hidden in score history by default).
 */
public final class EventTypes {

    public static final String REGULAR = "REGULAR";
    public static final String PLAYOFF = "PLAYOFF";
    public static final String PRACTICE = "PRACTICE";

    private static final Map<String, Integer> DEFAULTS = Map.of(REGULAR, 1, PLAYOFF, 3, PRACTICE, 0);

    private EventTypes() {
    }

    public static int defaultMultiple(String type) {
        Integer d = DEFAULTS.get(type);
        if (d == null) {
            throw new IllegalArgumentException("Unknown event type " + type + ": use REGULAR, PLAYOFF or PRACTICE");
        }
        return d;
    }

    /** @throws IllegalArgumentException with a message an admin can act on */
    public static void validate(String type, Integer multiple) {
        defaultMultiple(type);
        if (multiple == null || multiple < 0) {
            throw new IllegalArgumentException("Point multiple must be 0 or more");
        }
        if (PRACTICE.equals(type) && multiple != 0) {
            throw new IllegalArgumentException("A PRACTICE event has no Cup points: its point multiple must be 0");
        }
    }

    /** Upper-cases the type, fills a missing type with REGULAR and a missing multiple with the type's default. */
    public static void normalise(Event e) {
        String type = e.getEventType() == null || e.getEventType().isBlank()
                ? REGULAR : e.getEventType().trim().toUpperCase(Locale.ROOT);
        e.setEventType(type);
        if (e.getPointMultiple() == null && DEFAULTS.containsKey(type)) {
            e.setPointMultiple(DEFAULTS.get(type));
        }
    }

    public static boolean isPractice(Event e) {
        return e != null && PRACTICE.equals(e.getEventType());
    }

    public static boolean isPlayoff(Event e) {
        return e != null && PLAYOFF.equals(e.getEventType());
    }
}

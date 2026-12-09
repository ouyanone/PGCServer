package com.shiyuan.service;

import java.util.List;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.shiyuan.dao.entity.db.Event;
import com.shiyuan.dao.entity.db.Season;
import com.shiyuan.dao.repository.EventRepository;
import com.shiyuan.dao.repository.PlayerRepository;
import com.shiyuan.dao.repository.SeasonPointsRepository;
import com.shiyuan.dao.repository.SeasonRepository;

/**
 * What happens when an event's status, type or multiplier changes, from either edit path (the status endpoint
 * used by "Mark as STARTED", and the Edit dialog's PUT). Design 2026-12-09.
 *
 * <ul>
 *   <li>Into STARTED: snapshot handicaps, then start a new PGC Cup season if this is the season's first
 *       non-practice event (save last season's standings, then every player to 0).</li>
 *   <li>Into FINISHED/CLOSED from not played: recalculate the event's players' handicaps (not for practice) and the
 *       season's Cup points.</li>
 *   <li>A played event whose type or multiplier changed: recalculate the season's points, and its players'
 *       handicaps if it moved into or out of PRACTICE.</li>
 * </ul>
 */
@Service
public class EventLifecycleService {

    private static final Logger log = LoggerFactory.getLogger(EventLifecycleService.class);
    private static final List<String> PLAYED = List.of("FINISHED", "CLOSED");
    private static final List<String> BEGUN = List.of("STARTED", "FINISHED", "CLOSED");

    /**
     * The event's state before the save, as plain values (the entity itself may be updated in place), and the
     * newest season with a begun Cup event at that moment.
     */
    public record Snapshot(String status, String eventType, Integer pointMultiple, Long latestBegunSeasonId) {
        public static Snapshot of(Event e, Long latestBegunSeasonId) {
            return e == null ? new Snapshot(null, null, null, latestBegunSeasonId)
                    : new Snapshot(e.getStatus(), e.getEventType(), e.getPointMultiple(), latestBegunSeasonId);
        }
    }

    @Autowired EventService eventService;
    @Autowired HandicapService handicapService;
    @Autowired PointsService pointsService;
    @Autowired EventRepository eventRepository;
    @Autowired SeasonRepository seasonRepository;
    @Autowired SeasonPointsRepository seasonPointsRepository;
    @Autowired PlayerRepository playerRepository;

    @Transactional
    public void afterChange(Snapshot before, Event after) {
        String was = before.status();
        String now = after.getStatus();
        Long seasonId = after.getSeason() == null ? null : after.getSeason().getId();

        // A new Cup season: this change made the event's season the newest one with a begun Cup event, by any
        // route (started, finished straight from INIT, moved into the season, or a practice event made regular).
        // Older seasons never qualify, so starting a back-dated season's first event can't wipe the standings.
        if (seasonId != null && !EventTypes.isPractice(after) && isBegun(now)
                && seasonId.equals(pointsService.latestBegunSeasonId())
                && !seasonId.equals(before.latestBegunSeasonId())) {
            startNewSeason(after);
        }

        if (is(now, "STARTED") && !is(was, "STARTED")) {
            eventService.copyPgcHandicapToScores(after.getId());
        }

        boolean playedNow = isPlayed(now);
        if (playedNow && !isPlayed(was)) {
            if (!EventTypes.isPractice(after)) {
                int updated = handicapService.recalculateForEvent(after.getId());
                log.info("Event {} reached {}; recalculated handicaps for {} player(s)", after.getId(), now, updated);
            }
            pointsService.recalculateSeason(seasonId);
            return;
        }

        boolean typeChanged = !Objects.equals(before.eventType(), after.getEventType());
        boolean multipleChanged = !Objects.equals(before.pointMultiple(), after.getPointMultiple());
        if (playedNow && (typeChanged || multipleChanged)) {
            // Handicaps first, points last: a handicap save must never follow the points update (review finding).
            boolean practiceBefore = EventTypes.PRACTICE.equals(before.eventType());
            if (practiceBefore != EventTypes.isPractice(after)) {
                handicapService.recalculateForEvent(after.getId());
            }
            pointsService.recalculateSeason(seasonId);
            log.info("Played event {} changed to {} x{}; recalculated", after.getId(), after.getEventType(),
                    after.getPointMultiple());
        }
    }

    /** Saves the previous season's standings (unless already saved) and sets every player's Cup points to 0. */
    void startNewSeason(Event event) {
        Season season = event.getSeason();
        List<Season> ended = season.getStart() == null ? List.of() : seasonRepository.findEndedBefore(season.getStart());
        Season previous = ended.isEmpty() ? null : ended.get(0);
        if (previous != null) {
            if (seasonPointsRepository.existsBySeasonId(previous.getId())) {
                log.info("Season {} standings already saved; no reset", previous.getId());
                return;
            }
            pointsService.saveSeasonStandings(previous.getId());
        }
        int zeroed = playerRepository.zeroAllPgcPoints();
        log.info("New PGC Cup season {} began with event {}; saved season {}; reset {} player(s) to 0",
                season.getId(), event.getId(), previous == null ? "none" : previous.getId(), zeroed);
    }

    private static boolean isBegun(String status) {
        return status != null && BEGUN.stream().anyMatch(s -> s.equalsIgnoreCase(status));
    }

    private static boolean isPlayed(String status) {
        return status != null && PLAYED.stream().anyMatch(s -> s.equalsIgnoreCase(status));
    }

    private static boolean is(String status, String expected) {
        return status != null && status.equalsIgnoreCase(expected);
    }
}

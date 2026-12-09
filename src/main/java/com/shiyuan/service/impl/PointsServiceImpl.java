package com.shiyuan.service.impl;

import com.shiyuan.dao.entity.db.*;
import com.shiyuan.dao.repository.*;
import com.shiyuan.dto.EventScoreDetail;
import com.shiyuan.service.CupPointsCalculator;
import com.shiyuan.service.EventTypes;
import com.shiyuan.service.PointsService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Date;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class PointsServiceImpl implements PointsService {

    @Autowired private EventRepository eventRepository;
    @Autowired private PlayerScoreRepository playerScoreRepository;
    @Autowired private PlayerRepository playerRepository;
    @Autowired private SeasonRepository seasonRepository;
    @Autowired private RewardRepository rewardRepository;
    @Autowired private SeasonPointsRepository seasonPointsRepository;

    /** Statuses after which an event's scores count for Cup points. */
    private static final List<String> PLAYED = List.of("FINISHED", "CLOSED");
    /** Statuses that mark a season as begun (its first Cup event has been started). */
    private static final List<String> BEGUN = List.of("STARTED", "FINISHED", "CLOSED");

    @Override
    @Transactional
    public void calculateCurrentSeasonPoints() {
        Long seasonId = activeSeasonId();
        if (seasonId != null) {
            recalculateSeason(seasonId);
        }
    }

    @Override
    @Transactional
    public void recalculateSeason(Long seasonId) {
        if (seasonId == null) {
            return;
        }
        Map<Long, Integer> totals = calculateSeason(seasonId);
        if (seasonId.equals(activeSeasonId())) {
            // Write totals directly via @Modifying query (bypasses the entity cache); 0 for active players
            // without a result this season.
            for (Player player : playerRepository.findByIsActiveTrueOrderByPgcPointsDesc()) {
                playerRepository.updatePgcPoints(player.getId(), totals.getOrDefault(player.getId(), 0));
            }
        } else if (seasonPointsRepository.existsBySeasonId(seasonId)) {
            writeStandings(seasonId, totals);
        }
    }

    @Override
    public Long activeSeasonId() {
        Long begun = latestBegunSeasonId();
        if (begun != null) {
            return begun;
        }
        Season today = seasonRepository.findCurrentSeason(Date.valueOf(LocalDate.now()));
        return today == null ? null : today.getId();
    }

    @Override
    public Long latestBegunSeasonId() {
        List<Event> begun = eventRepository.findCupEventsNewestSeasonFirst(BEGUN);
        if (begun != null && !begun.isEmpty() && begun.get(0).getSeason() != null) {
            return begun.get(0).getSeason().getId();
        }
        return null;
    }

    @Override
    @Transactional
    public void saveSeasonStandings(Long seasonId) {
        writeStandings(seasonId, calculateSeason(seasonId));
    }

    /** Every finished event's points saved on its scores (game_point); returns the season totals by player. */
    private Map<Long, Integer> calculateSeason(Long seasonId) {
        List<CupPointsCalculator.EventResult> results = new ArrayList<>();
        for (Event event : eventRepository.findBySeasonIdAndStatusIn(seasonId, PLAYED)) {
            int multiple = EventTypes.isPractice(event) || event.getPointMultiple() == null ? 0 : event.getPointMultiple();
            List<PlayerScore> scores = playerScoreRepository.getPlayerScoreForEvent(event.getId());
            Map<Long, Integer> points = CupPointsCalculator.eventPoints(scores, multiple);
            for (PlayerScore ps : scores) {
                if (ps.getScore() != null && ps.getScore() > 0 && ps.getPlayer() != null) {
                    ps.setGamePoint(points.getOrDefault(ps.getPlayer().getId(), 0));
                    playerScoreRepository.save(ps);
                }
            }
            results.add(new CupPointsCalculator.EventResult(event.getId(), event.getEventType(), multiple, scores));
        }
        return CupPointsCalculator.seasonTotals(results);
    }

    /** Replaces a season's saved standings: active players with points above 0, ranks shared on ties (1, 1, 3). */
    private void writeStandings(Long seasonId, Map<Long, Integer> totals) {
        List<long[]> rows = new ArrayList<>();
        for (Player player : playerRepository.findByIsActiveTrueOrderByPgcPointsDesc()) {
            int points = totals.getOrDefault(player.getId(), 0);
            if (points > 0) {
                rows.add(new long[] {player.getId(), points});
            }
        }
        rows.sort((a, b) -> Long.compare(b[1], a[1]));
        List<SeasonPoints> standings = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();
        int rank = 0;
        for (int i = 0; i < rows.size(); i++) {
            if (i == 0 || rows.get(i)[1] != rows.get(i - 1)[1]) {
                rank = i + 1;
            }
            standings.add(new SeasonPoints(seasonId, rows.get(i)[0], (int) rows.get(i)[1], rank, now));
        }
        seasonPointsRepository.deleteBySeasonId(seasonId);
        seasonPointsRepository.saveAll(standings);
    }

    @Override
    public List<Player> getStandings() {
        return playerRepository.findByIsActiveTrueOrderByPgcPointsDesc();
    }

    @Override
    public List<EventScoreDetail> getCurrentSeasonGameScores() {
        Season currentSeason = seasonRepository.findCurrentSeason(Date.valueOf(LocalDate.now()));
        if (currentSeason == null) return Collections.emptyList();

        List<Event> events = eventRepository.findBySeasonIdAndStatusIn(
                currentSeason.getId(), List.of("FINISHED", "CLOSED"));

        events.sort(Comparator.comparing(Event::getEventDate).reversed());
        return events.stream().map(this::buildEventScoreDetail).collect(Collectors.toList());
    }

    @Override
    public EventScoreDetail getEventScoreDetail(Long eventId) {
        Event event = eventRepository.findById(eventId.longValue());
        if (event == null) return null;
        return buildEventScoreDetail(event);
    }

    @Override
    public List<EventScoreDetail> getTournamentScoreDetails(Long tournamentId) {
        List<Event> all = (List<Event>) eventRepository.findAllByOrderByEventDateDesc();
        return all.stream()
                .filter(e -> tournamentId.equals(e.getTournamentId())
                        && ("FINISHED".equals(e.getStatus()) || "CLOSED".equals(e.getStatus())))
                .sorted(Comparator.comparing(Event::getEventDate).reversed())
                .map(this::buildEventScoreDetail)
                .collect(Collectors.toList());
    }

    private EventScoreDetail buildEventScoreDetail(Event event) {
        List<PlayerScore> scores = playerScoreRepository.getPlayerScoreForEvent(event.getId());
        List<EventScoreDetail.PlayerScoreRow> rows = scores.stream()
                .filter(s -> s.getScore() != null && s.getScore() > 0)
                .sorted(Comparator.comparingInt(PlayerScore::getScore)
                        .thenComparing(Comparator.comparingInt(
                                (PlayerScore s) -> s.getGamePoint() != null ? s.getGamePoint() : 0).reversed()))
                .map(s -> {
                    String name = s.getPlayer().getfName() + " " + s.getPlayer().getlName();
                    return new EventScoreDetail.PlayerScoreRow(
                            name,
                            s.getPlayer().getGender(),
                            s.getPlayer().getPgcHandicap(),
                            s.getPlayer().getHandicap(),
                            s.getHole1(), s.getHole2(), s.getHole3(),
                            s.getHole4(), s.getHole5(), s.getHole6(),
                            s.getHole7(), s.getHole8(), s.getHole9(),
                            s.getHole10(), s.getHole11(), s.getHole12(),
                            s.getHole13(), s.getHole14(), s.getHole15(),
                            s.getHole16(), s.getHole17(), s.getHole18(),
                            s.getScore(), s.getNetScore(), s.getGamePoint()
                    );
                }).collect(Collectors.toList());

        String courseName = event.getCourse() != null ? event.getCourse().getCourseName() : "";
        Course course = event.getCourse();
        Integer[] pars = course != null ? new Integer[]{
            course.getHole1(),  course.getHole2(),  course.getHole3(),
            course.getHole4(),  course.getHole5(),  course.getHole6(),
            course.getHole7(),  course.getHole8(),  course.getHole9(),
            course.getHole10(), course.getHole11(), course.getHole12(),
            course.getHole13(), course.getHole14(), course.getHole15(),
            course.getHole16(), course.getHole17(), course.getHole18()
        } : new Integer[18];

        List<EventScoreDetail.RewardRow> rewardRows = rewardRepository.findRewardsByEventId(event.getId())
                .stream().map(r -> {
                    String playerName = r.getPlayer() != null
                            ? r.getPlayer().getfName() + " " + r.getPlayer().getlName()
                            : "";
                    return new EventScoreDetail.RewardRow(
                            r.getRewardName(), r.getRewardDesc(), r.getRewardStory(),
                            playerName, r.getDisplayOrder(), r.getRewardGroup());
                }).collect(Collectors.toList());

        int tournamentTotalEvents = (event.getTournament() != null && event.getTournament().getEvents() != null)
                ? event.getTournament().getEvents().size() : 0;

        return new EventScoreDetail(event.getId(), event.getEventName(),
                event.getEventDate(), courseName, pars,
                event.getTournamentId(), event.getTournamentName(), tournamentTotalEvents,
                rows, rewardRows);
    }
}

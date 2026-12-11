package com.shiyuan;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

import com.shiyuan.dao.entity.db.Event;
import com.shiyuan.dao.entity.db.Season;
import com.shiyuan.dao.entity.db.Tournament;
import com.shiyuan.dto.ChatResponse;
import com.shiyuan.dto.PlayerScoreHistory;

/**
 * Pins the JSON the UI reads, written with the application's own JSON mapper, before the Jackson 3 upgrade
 * (Boot 4 plan, 2026-12-11): dates stay "yyyy-MM-dd" strings, hidden fields stay hidden, nulls stay out.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
class JsonShapeTest {

    @Autowired MockMvc mvc; // forces the web layer's JSON setup to be the one under test
    @Autowired tools.jackson.databind.json.JsonMapper mapper; // Boot 4: the Jackson 3 mapper the web layer writes with

    private String json(Object o) {
        return mapper.writeValueAsString(o);
    }

    @Test
    void event_datesAsText_tournamentHidden_cupFieldsPresent() throws Exception {
        Event e = new Event();
        e.setId(7L);
        e.setEventName("Final");
        e.setEventDate(LocalDate.of(2026, 12, 13));
        e.setEventType("PLAYOFF");
        e.setPointMultiple(3);
        Season s = new Season();
        s.setId(3L);
        e.setSeason(s);
        e.setTournament(new Tournament());
        String out = json(e);
        assertThat(out).contains("\"eventDate\":\"2026-12-13\"").contains("\"eventType\":\"PLAYOFF\"")
                .contains("\"pointMultiple\":3").doesNotContain("\"tournament\"");
    }

    @Test
    void scoreHistoryRound_dateAsText() throws Exception {
        PlayerScoreHistory.Round r = new PlayerScoreHistory.Round();
        r.setEventDate(LocalDate.of(2026, 7, 11));
        r.setEventType("REGULAR");
        PlayerScoreHistory h = new PlayerScoreHistory();
        h.setRounds(List.of(r));
        assertThat(json(h)).contains("\"eventDate\":\"2026-07-11\"").contains("\"eventType\":\"REGULAR\"");
    }

    /** Jackson 2 wrote java.sql.Date as its toString(); Jackson 3 writes a UTC timestamp, a day early east of UTC. */
    @Test
    void season_datesAsText() {
        Season s = new Season();
        s.setStart(java.sql.Date.valueOf("2026-01-01"));
        s.setEnd(java.sql.Date.valueOf("2026-12-31"));
        assertThat(json(s)).contains("\"start\":\"2026-01-01\"").contains("\"end\":\"2026-12-31\"");
    }

    /** getfName()/getlName() are not bean getters to Jackson 3; the UI reads and sends fName/lName. */
    @Test
    void player_firstAndLastName_bothWays() {
        com.shiyuan.dao.entity.db.Player p = new com.shiyuan.dao.entity.db.Player();
        p.setfName("Ann");
        p.setlName("Lee");
        assertThat(json(p)).contains("\"fName\":\"Ann\"").contains("\"lName\":\"Lee\"")
                .doesNotContain("\"fname\"");
        com.shiyuan.dao.entity.db.Player read =
                mapper.readValue("{\"fName\":\"Bo\",\"lName\":\"Wu\"}", com.shiyuan.dao.entity.db.Player.class);
        assertThat(read.getfName()).isEqualTo("Bo");
        assertThat(read.getlName()).isEqualTo("Wu");
        com.shiyuan.dao.entity.PlayerGolfScoreEntrys e = new com.shiyuan.dao.entity.PlayerGolfScoreEntrys();
        e.setfName("Cy");
        e.setlName("Ma");
        assertThat(json(e)).contains("\"fName\":\"Cy\"").contains("\"lName\":\"Ma\"");
    }

    /** A form left blank sends null for a number; Jackson 2 read that as 0, Jackson 3 rejects it by default (HTTP 400). */
    @Test
    void player_nullForNumber_readsAsZero() {
        com.shiyuan.dao.entity.db.Player read = mapper.readValue(
                "{\"fName\":\"Bo\",\"handicap\":null,\"level\":null}", com.shiyuan.dao.entity.db.Player.class);
        assertThat(read.getHandicap()).isZero();
        assertThat(read.getLevel()).isZero();
    }

    /** A cleared form field can also send "" for a number; Jackson 2 read it as 0 (primitive) or null (boxed). */
    @Test
    void emptyStringForNumber_readsAsZeroOrNull() {
        com.shiyuan.dao.entity.db.Player read = mapper.readValue(
                "{\"handicap\":\"\",\"level\":\"\",\"pgcHandicap\":\"\"}", com.shiyuan.dao.entity.db.Player.class);
        assertThat(read.getHandicap()).isZero();
        assertThat(read.getLevel()).isZero();
        assertThat(read.getPgcHandicap()).isNull();
    }

    @Test
    void chatResponse_leavesOutNulls() throws Exception {
        assertThat(json(ChatResponse.answer("x"))).isEqualTo("{\"answer\":\"x\"}");
        assertThat(json(ChatResponse.refusal("budget", "m"))).doesNotContain("\"answer\"").doesNotContain("\"tools\"");
    }

    /** Mapper-independent: the real events endpoint, as the UI reads it. Survives the Jackson 3 upgrade unchanged. */
    @Test
    void eventsEndpoint_datesAsText_cupFieldsPresent() throws Exception {
        String body = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/webapi/events"))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).startsWith("[").containsPattern("\"eventDate\":\"\\d{4}-\\d{2}-\\d{2}\"")
                .contains("\"eventType\":\"").contains("\"pointMultiple\":").doesNotContain("\"tournament\":{");
    }
}

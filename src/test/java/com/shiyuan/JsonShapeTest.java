package com.shiyuan;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;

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
    @Autowired org.springframework.http.converter.json.AbstractJackson2HttpMessageConverter converter;

    private String json(Object o) throws Exception {
        return converter.getObjectMapper().writeValueAsString(o);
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

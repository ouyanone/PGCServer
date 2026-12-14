package com.shiyuan.controller;

import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.shiyuan.service.ScoreService;

/**
 * The Upload Score page reads every reply as JSON. A bare word like {@code successful} is not JSON, so the
 * browser reported a failed upload although every score had been saved (playoff upload, 2026-12-13).
 */
class ScoreUploadReplyTest {

    private MockMvc mvc() {
        ScoreController controller = new ScoreController();
        controller.scoreService = mock(ScoreService.class);
        return MockMvcBuilders.standaloneSetup(controller)
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver()).build();
    }

    @Test
    void submitScores_repliesWithJson() throws Exception {
        mvc().perform(post("/webapi/event/scores").param("eventId", "1156")
                        .contentType(MediaType.APPLICATION_JSON).content("[]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("successful"));
    }

    @Test
    void addEventPlayers_repliesWithJson() throws Exception {
        mvc().perform(post("/webapi/event/create/playerscores")
                        .contentType(MediaType.APPLICATION_JSON).content("[]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("successful"));
    }
}

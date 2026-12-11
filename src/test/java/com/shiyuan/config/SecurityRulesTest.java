package com.shiyuan.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Pins who may reach what, before the Spring Security 7 upgrade (Boot 4 plan, 2026-12-11).
 * "Open" means security doesn't stop the request (any status except 401/403).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
class SecurityRulesTest {

    @Autowired MockMvc mvc;

    private int status(org.springframework.test.web.servlet.RequestBuilder r) throws Exception {
        return mvc.perform(r).andReturn().getResponse().getStatus();
    }

    @Test
    void publicEventsListIsOpen() throws Exception {
        assertThat(status(get("/webapi/events"))).isNotIn(401, 403);
    }

    @Test
    void staticFilesAreOpen() throws Exception {
        assertThat(status(get("/no-such-bundle.js"))).isNotIn(401, 403);
        assertThat(status(get("/no-such-style.css"))).isNotIn(401, 403);
    }

    @Test
    void adminEndpointNeedsSignIn() throws Exception {
        assertThat(status(post("/webapi/admin/points/calculate"))).isIn(401, 403);
    }

    @Test
    void chatNeedsSignIn() throws Exception {
        assertThat(status(post("/webapi/chat/spring").contentType(MediaType.APPLICATION_JSON).content("{\"question\":\"hi\"}")))
                .isIn(401, 403);
    }
}

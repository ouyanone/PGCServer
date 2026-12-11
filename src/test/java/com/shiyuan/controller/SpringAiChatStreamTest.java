package com.shiyuan.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.shiyuan.chat.ChatBudget;
import com.shiyuan.chat.ChatHistoryService;
import com.shiyuan.chat.ChatLimits;
import com.shiyuan.chat.ChatRole;
import com.shiyuan.chat.ChatUsage;
import com.shiyuan.chat.McpUnauthorizedException;
import com.shiyuan.chat.MemberTokenProvider;
import com.shiyuan.chat.ModelUnavailableException;
import com.shiyuan.chat.PlayerRef;
import com.shiyuan.chat.PlayerResolver;
import com.shiyuan.chat.SignInRequiredException;
import com.shiyuan.chat.springai.ChatProgress;
import com.shiyuan.chat.springai.SpringAiChatAssistant;

/** {@code POST /webapi/chat/spring/stream} through the real security filter chain, collaborators mocked. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
@ExtendWith(OutputCaptureExtension.class)
class SpringAiChatStreamTest {

    private static final String THINKING = "event: status\ndata: {\"text\":\"thinking…\"}\n\n";

    @Autowired MockMvc mvc;

    @MockitoBean ChatBudget budget;
    @MockitoBean ChatLimits limits;
    @MockitoBean PlayerResolver players;
    @MockitoBean MemberTokenProvider tokens;
    @MockitoBean SpringAiChatAssistant assistant;
    @MockitoBean ChatHistoryService history;

    @BeforeEach
    void happyDefaults() {
        when(limits.tryConsume(anyString())).thenReturn(true);
        when(players.resolve(any())).thenReturn(Optional.of(new PlayerRef(42, "Jane Lee")));
        when(tokens.accessToken(any(), any(), any())).thenReturn("member-token");
        when(history.recent("sub-A")).thenReturn(List.of());
    }

    private MockHttpServletResponse ask(String question, String profile) throws Exception {
        return mvc.perform(post("/webapi/chat/spring/stream")
                .with(oidcLogin().idToken(t -> t.subject("sub-A").claim("profile", profile)))
                .contentType(MediaType.APPLICATION_JSON).content("{\"question\":\"" + question + "\"}"))
                .andReturn().getResponse();
    }

    private MockHttpServletResponse ask() throws Exception {
        return ask("Where am I?", "member");
    }

    private static String body(MockHttpServletResponse r) {
        return new String(r.getContentAsByteArray(), StandardCharsets.UTF_8);
    }

    private interface Script {
        String run(ChatUsage usage, ChatProgress progress);
    }

    private void assistantDoes(Script script) {
        when(assistant.answer(anyString(), any(), any(), anyString(), any(), any(), any(), any())).thenAnswer(inv ->
                script.run(inv.getArgument(4), inv.getArgument(7)));
    }

    private void verifyNotAsked() {
        verify(assistant, never()).answer(anyString(), any(), any(), anyString(), any(), any(), any(), any());
    }

    private static void assertPlainJson(MockHttpServletResponse r) {
        assertThat(r.getContentType()).startsWith("application/json");
    }

    private static long endings(String body) {
        return body.lines().filter(l -> l.equals("event: done") || l.equals("event: refusal")).count();
    }

    @Test
    void signedOut_401() throws Exception {
        assertThat(mvc.perform(post("/webapi/chat/spring/stream").contentType(MediaType.APPLICATION_JSON)
                .content("{\"question\":\"hi\"}")).andReturn().getResponse().getStatus()).isEqualTo(401);
        verifyNotAsked();
    }

    @Test
    void tooLong_400json() throws Exception {
        MockHttpServletResponse r = ask("x".repeat(501), "member");
        assertThat(r.getStatus()).isEqualTo(400);
        assertPlainJson(r);
        verify(limits, never()).tryConsume(anyString());
    }

    @Test
    void budgetAndDailyLimit_plainJson() throws Exception {
        when(limits.tryConsume("sub-A")).thenReturn(false);
        MockHttpServletResponse r = ask();
        assertPlainJson(r);
        assertThat(body(r)).contains("\"refusal\":\"daily_limit\"");
        when(budget.exhausted()).thenReturn(true);
        r = ask();
        assertPlainJson(r);
        assertThat(body(r)).contains("\"refusal\":\"budget\"");
        verifyNotAsked();
    }

    @Test
    void tokenExpired_401jsonRefunded() throws Exception {
        when(tokens.accessToken(any(), any(), any())).thenThrow(new SignInRequiredException("expired"));
        MockHttpServletResponse r = ask();
        assertThat(r.getStatus()).isEqualTo(401);
        assertPlainJson(r);
        verify(limits, times(1)).refund("sub-A");
        verifyNotAsked();
    }

    @Test
    void answer_statusTextDone() throws Exception {
        assistantDoes((usage, progress) -> {
            progress.status("Checking standings…");
            progress.text("You're ");
            progress.text("#7.");
            usage.add(1200, 100, new BigDecimal("0.0034"));
            usage.addTool("get_standings");
            return "You're #7.";
        });
        MockHttpServletResponse r = ask();
        assertThat(r.getStatus()).isEqualTo(200);
        assertThat(r.getContentType()).isEqualTo("text/event-stream;charset=UTF-8");
        assertThat(body(r)).isEqualTo(THINKING
                + "event: status\ndata: {\"text\":\"Checking standings…\"}\n\n"
                + "event: text\ndata: {\"text\":\"You're \"}\n\n"
                + "event: text\ndata: {\"text\":\"#7.\"}\n\n"
                + "event: done\ndata: {\"answer\":\"You're #7.\",\"tools\":[\"get_standings\"]}\n\n");
        verify(history).save("sub-A", "Where am I?", "You're #7.");
        verify(budget).record(new BigDecimal("0.0034"), 1200L, 100L);
        verify(limits, never()).refund(anyString());
        verify(assistant).answer(eq("Where am I?"), eq(Optional.of(new PlayerRef(42, "Jane Lee"))), eq(List.of()),
                eq("member-token"), any(), any(), eq(ChatRole.MEMBER), any());
    }

    @Test
    void adminProfile_passesAdminRole() throws Exception {
        assistantDoes((usage, progress) -> "Done.");
        ask("Create a tournament", "admin");
        verify(assistant).answer(anyString(), any(), any(), anyString(), any(), any(), eq(ChatRole.ADMIN), any());
    }

    @Test
    void modelFails_refusalUnavailable() throws Exception {
        assistantDoes((usage, progress) -> {
            progress.text("You're");
            usage.add(500, 50, new BigDecimal("0.0015"));
            throw new ModelUnavailableException("model call failed");
        });
        String body = body(ask());
        assertThat(body).contains("event: refusal\ndata: {").contains("\"refusal\":\"unavailable\"");
        assertThat(endings(body)).isEqualTo(1);
        verify(limits, times(1)).refund("sub-A");
        verify(budget).record(new BigDecimal("0.0015"), 500L, 50L);
        verify(history, never()).save(anyString(), anyString(), anyString());
    }

    @Test
    void mcpRejectsToken_refusalSignin() throws Exception {
        assistantDoes((usage, progress) -> {
            throw new McpUnauthorizedException("mcp tools/call: HTTP 401");
        });
        MockHttpServletResponse r = ask();
        assertThat(r.getStatus()).isEqualTo(200);
        assertThat(body(r)).contains("\"refusal\":\"signin\"");
        assertThat(endings(body(r))).isEqualTo(1);
        verify(limits, times(1)).refund("sub-A");
    }

    @Test
    void unexpectedError_refusalUnavailable(CapturedOutput log) throws Exception {
        assistantDoes((usage, progress) -> {
            throw new IllegalArgumentException("secret detail");
        });
        String body = body(ask());
        assertThat(body).contains("\"refusal\":\"unavailable\"").contains("try again");
        assertThat(endings(body)).isEqualTo(1);
        verify(limits, times(1)).refund("sub-A");
        assertThat(log.getOut()).contains("outcome=error:IllegalArgumentException").doesNotContain("secret detail")
                .doesNotContain("Where am I?");
    }

    /** Something was changed before it broke: "try again" would repeat it. */
    @Test
    void unexpectedErrorAfterAdminChange_notTryAgain() throws Exception {
        assistantDoes((usage, progress) -> {
            usage.addTool("admin_create_event");
            throw new IllegalArgumentException("boom");
        });
        String body = body(ask("Create an event", "admin"));
        assertThat(body).contains("may be partly done").doesNotContain("try again");
        assertThat(endings(body)).isEqualTo(1);
    }

    @Test
    void historySaveFails_answerStillArrives(CapturedOutput log) throws Exception {
        assistantDoes((usage, progress) -> "You're #7.");
        doThrow(new IllegalStateException("db down")).when(history).save(anyString(), anyString(), anyString());
        String body = body(ask());
        assertThat(body).contains("event: done\ndata: {\"answer\":\"You're #7.\"");
        assertThat(endings(body)).isEqualTo(1);
        assertThat(log.getOut()).contains("chat history not saved: IllegalStateException");
    }

    @Test
    void databaseDownAfterAnswer_answerStillArrives() throws Exception {
        assistantDoes((usage, progress) -> {
            usage.add(1200, 100, new BigDecimal("0.0034"));
            return "You're #7.";
        });
        doThrow(new IllegalStateException("db down")).when(history).save(anyString(), anyString(), anyString());
        doThrow(new IllegalStateException("db down")).when(budget).record(any(), anyLong(), anyLong());
        String body = body(ask());
        assertThat(body).contains("event: done\ndata: {\"answer\":\"You're #7.\"");
        assertThat(endings(body)).isEqualTo(1);
    }

    @Test
    void databaseDownWhenClaudeFails_stillEnds() throws Exception {
        assistantDoes((usage, progress) -> {
            throw new ModelUnavailableException("model call failed");
        });
        doThrow(new IllegalStateException("db down")).when(limits).refund(anyString());
        String body = body(ask());
        assertThat(body).contains("\"refusal\":\"unavailable\"");
        assertThat(endings(body)).isEqualTo(1);
    }

    @Test
    void logLine_hasTimings(CapturedOutput log) throws Exception {
        assistantDoes((usage, progress) -> {
            progress.text("You're #7.");
            return "You're #7.";
        });
        ask();
        assertThat(log.getOut()).containsPattern("chat impl=springai-stream sub=sub-A outcome=answered .* firstMs=\\d+ totalMs=\\d+")
                .doesNotContain("member-token").doesNotContain("Where am I?").doesNotContain("You're #7.");
    }
}

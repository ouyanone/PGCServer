package com.shiyuan.controller;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

import com.shiyuan.dto.ChatResponse;

import tools.jackson.databind.json.JsonMapper;

class ChatEventsTest {

    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private final ChatEvents events = new ChatEvents(response, JsonMapper.shared());

    private String sent() {
        return new String(response.getContentAsByteArray(), StandardCharsets.UTF_8);
    }

    @Test
    void headers_eventStreamNoBuffering() {
        assertThat(events.isOpen()).isFalse();
        events.open();
        assertThat(events.isOpen()).isTrue();
        assertThat(response.getContentType()).isEqualTo("text/event-stream;charset=UTF-8");
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(response.getHeader("X-Accel-Buffering")).isEqualTo("no");
    }

    @Test
    void newlinesAndChinese_oneDataLine() {
        events.open();
        events.text("球\n\nevent: done");
        assertThat(sent()).isEqualTo("event: text\ndata: {\"text\":\"球\\n\\nevent: done\"}\n\n");
        assertThat(response.isCommitted()).isTrue();
    }

    @Test
    void statusAndEndings() {
        events.open();
        events.status("thinking…");
        events.done(ChatResponse.answer("x", List.of("get_standings")));
        assertThat(sent()).isEqualTo("event: status\ndata: {\"text\":\"thinking…\"}\n\n"
                + "event: done\ndata: {\"answer\":\"x\",\"tools\":[\"get_standings\"]}\n\n");
    }

    @Test
    void onlyOneEnding() {
        events.open();
        events.refusal(ChatResponse.refusal("unavailable", "later"));
        events.done(ChatResponse.answer("x"));
        events.text("y");
        assertThat(sent()).startsWith("event: refusal\ndata: {").contains("\"refusal\":\"unavailable\"")
                .contains("\"message\":\"later\"").containsOnlyOnce("event: ");
    }

    @Test
    void firstTextMillis_onlyOnceTextIsSent() {
        events.open();
        events.status("thinking…");
        assertThat(events.firstTextMillis()).isEmpty();
        events.text("x");
        assertThat(events.firstTextMillis()).isPresent();
    }

    /** The member closed the page: the question still finishes and is saved. */
    @Test
    void brokenConnection_neverThrows() {
        int[] writes = {0};
        ChatEvents broken = new ChatEvents(new MockHttpServletResponse() {
            @Override
            public ServletOutputStream getOutputStream() {
                return new ServletOutputStream() {
                    @Override
                    public void write(int b) throws IOException {
                        writes[0]++;
                        throw new IOException("Broken pipe");
                    }

                    @Override
                    public boolean isReady() {
                        return true;
                    }

                    @Override
                    public void setWriteListener(WriteListener l) {
                    }
                };
            }
        }, JsonMapper.shared());
        broken.open();
        broken.text("a");
        broken.text("b");
        broken.done(ChatResponse.answer("ab"));
        assertThat(writes[0]).isEqualTo(1);
    }
}

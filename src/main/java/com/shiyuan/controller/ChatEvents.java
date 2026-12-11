package com.shiyuan.controller;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.OptionalLong;

import jakarta.servlet.http.HttpServletResponse;

import com.shiyuan.chat.springai.ChatProgress;
import com.shiyuan.dto.ChatResponse;

import tools.jackson.databind.json.JsonMapper;

/**
 * One streamed answer: server-sent events written straight to the response, each sent at once. If the member has gone,
 * it goes quiet rather than fail, so their question still finishes and is saved.
 */
final class ChatEvents implements ChatProgress {

    private final HttpServletResponse response;
    private final JsonMapper json;
    private final long start = System.nanoTime();
    private long firstTextMillis = -1;
    private boolean open;
    private boolean ended;

    ChatEvents(HttpServletResponse response, JsonMapper json) {
        this.response = response;
        this.json = json;
    }

    /** From here on the reply is a stream; until then it can still be an ordinary one. */
    void open() {
        open = true;
        response.setContentType("text/event-stream;charset=UTF-8");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Accel-Buffering", "no"); // nginx: pass each piece on, don't collect them
    }

    boolean isOpen() {
        return open;
    }

    @Override
    public void status(String text) {
        send("status", Map.of("text", text));
    }

    @Override
    public void text(String delta) {
        if (firstTextMillis < 0) {
            firstTextMillis = (System.nanoTime() - start) / 1_000_000;
        }
        send("text", Map.of("text", delta));
    }

    void done(ChatResponse answer) {
        send("done", answer);
        ended = true;
    }

    void refusal(ChatResponse refusal) {
        send("refusal", refusal);
        ended = true;
    }

    /** How long the member waited for the first text; empty if none was sent. */
    OptionalLong firstTextMillis() {
        return firstTextMillis < 0 ? OptionalLong.empty() : OptionalLong.of(firstTextMillis);
    }

    private void send(String event, Object data) {
        if (ended) {
            return;
        }
        byte[] bytes = ("event: " + event + "\ndata: " + json.writeValueAsString(data) + "\n\n")
                .getBytes(StandardCharsets.UTF_8);
        try {
            response.getOutputStream().write(bytes);
            response.flushBuffer();
        } catch (IOException | RuntimeException e) {
            ended = true; // the member has gone
        }
    }
}

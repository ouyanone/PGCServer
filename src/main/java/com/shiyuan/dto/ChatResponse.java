package com.shiyuan.dto;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Either an answer, or a refusal code ({@code daily_limit}, {@code budget}, {@code signin},
 * {@code unavailable}) with a sentence the panel can show as-is. A Spring AI answer also lists the
 * tools that ran for it ({@code tools}; the panel ignores it, the agent eval's live check reads it).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ChatResponse(String answer, String refusal, String message, List<String> tools) {

    public static ChatResponse answer(String text) {
        return new ChatResponse(text, null, null, null);
    }

    public static ChatResponse answer(String text, List<String> tools) {
        return new ChatResponse(text, null, null, List.copyOf(tools));
    }

    public static ChatResponse refusal(String code, String message) {
        return new ChatResponse(null, code, message, null);
    }
}

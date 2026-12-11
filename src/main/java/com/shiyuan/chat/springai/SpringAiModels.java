package com.shiyuan.chat.springai;

import java.time.Duration;
import java.util.function.Supplier;

import org.springframework.ai.anthropic.AnthropicCacheOptions;
import org.springframework.ai.anthropic.AnthropicCacheStrategy;
import org.springframework.ai.anthropic.AnthropicChatModel;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.model.ChatModel;

import com.anthropic.models.messages.OutputConfig;
import com.shiyuan.chat.ModelUnavailableException;

/**
 * Spring AI's Anthropic chat model, built on first use so a missing API key never stops the
 * app from starting (the Spring AI starter would demand the key at start-up).
 *
 * <p>One attempt per call, a 20 s read timeout, and tool execution switched off: the tool loop
 * belongs to {@link SpringAiChatAssistant}, which enforces the tool-call limit and deadline.
 */
public final class SpringAiModels implements Supplier<ChatModel> {

    static final Duration READ_TIMEOUT = Duration.ofSeconds(20);

    private final String apiKey;
    private final String baseUrl;
    private final String model;
    private final long maxTokens;
    private volatile ChatModel chatModel;

    public SpringAiModels(String apiKey, String baseUrl, String model, long maxTokens) {
        this.apiKey = apiKey;
        this.baseUrl = baseUrl;
        this.model = model;
        this.maxTokens = maxTokens;
    }

    @Override
    public ChatModel get() {
        if (apiKey == null || apiKey.isBlank()) {
            throw new ModelUnavailableException("Claude API key is not configured");
        }
        ChatModel m = chatModel;
        if (m == null) {
            synchronized (this) {
                if (chatModel == null) {
                    chatModel = build();
                }
                m = chatModel;
            }
        }
        return m;
    }

    private ChatModel build() {
        // Spring AI 2 builds on the official Anthropic Java SDK: the client's timeout and retries are set here.
        // One attempt (no SDK retries) and 20 s per call keep a question inside its 35 s deadline and nginx's 60 s.
        // No tool-execution switch any more: a Spring AI 2 ChatModel never runs tools itself, so the tool loop
        // stays in SpringAiChatAssistant.
        AnthropicChatOptions.Builder options = AnthropicChatOptions.builder();
        options.apiKey(apiKey);
        if (baseUrl != null && !baseUrl.isBlank()) {
            options.baseUrl(baseUrl);
        }
        // The SDK's Model type: Spring AI 2's generic model(String) doesn't reach the Anthropic request.
        options.model(com.anthropic.models.messages.Model.of(model));
        options.maxTokens(Math.toIntExact(maxTokens));
        options.maxRetries(0);
        options.timeout(READ_TIMEOUT);
        // Medium, not the model's default (high), for speed. Not low: it answered a club-rules question from general
        // golf knowledge without opening the rule book (agent eval r-5, 2026-12-11).
        options.effort(OutputConfig.Effort.MEDIUM);
        // The tool list and instructions are resent on every round of a question: let Claude reuse them.
        options.cacheOptions(AnthropicCacheOptions.builder()
                .strategy(AnthropicCacheStrategy.SYSTEM_AND_TOOLS).build());
        return AnthropicChatModel.builder().options(options.build()).build();
    }
}

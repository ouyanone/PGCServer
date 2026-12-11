package com.shiyuan.chat.springai;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.shiyuan.chat.ChatPricing;
import com.shiyuan.chat.ChatProperties;
import com.shiyuan.chat.QuestionLimits;

/** Beans for the Spring AI edition of the club assistant. Built by hand: no Spring AI starters. */
@Configuration
public class SpringAiChatConfig {

    static final Duration QUESTION_DEADLINE = Duration.ofSeconds(35);
    /** Must be the model the store file was embedded with (PGCRagLab Stage6ExportStoreTest). */
    static final String RULES_EMBEDDING_MODEL = "voyage-4";

    @Bean
    public SpringAiModels springAiModels(ChatProperties props) {
        return new SpringAiModels(props.getAnthropicApiKey(), props.getAnthropicBaseUrl(),
                props.getModel(), props.getMaxTokens());
    }

    @Bean
    public SpringAiChatAssistant springAiChatAssistant(SpringAiModels models, ChatProperties props, Clock chatClock,
            @Value("${pgc.chat.mcp-url:https://pgcgolf.club/mcp}") String mcpUrl,
            @Value("${pgc.chat.rules.store-file:}") String rulesStoreFile,
            @Value("${pgc.chat.rules.voyage-api-key:}") String voyageKey) {
        Map<String, ChatPricing.Price> prices = new HashMap<>();
        props.getPrice().forEach((model, p) ->
                prices.put(model, new ChatPricing.Price(p.inputPerMtok(), p.outputPerMtok())));
        ChatPricing pricing = new ChatPricing(prices);
        pricing.cost(props.getMemberModel(), 0, 0); // no price configured: fail at startup, not on the first question
        SpringAiModels memberModels = new SpringAiModels(props.getAnthropicApiKey(), props.getAnthropicBaseUrl(),
                props.getMemberModel(), props.getMaxTokens());
        return new SpringAiChatAssistant(
                new SpringAiChatAssistant.ModelChoice(memberModels, props.getMemberModel()),
                new SpringAiChatAssistant.ModelChoice(models, props.getModel()), pricing,
                new QuestionLimits(props.getMaxToolCalls(), QUESTION_DEADLINE),
                new QuestionLimits(props.getAdminMaxToolCalls(), Duration.ofSeconds(props.getAdminDeadlineSeconds())),
                mcpUrl, chatClock, rulesTool(rulesStoreFile, voyageKey));
    }

    /**
     * RAG Stage 6: the search_club_rules tool, only when a rule-book store file is configured (locally, on the
     * command line). Unset, as in production, the assistant is unchanged. A set path that doesn't exist, or a
     * missing Voyage key, fails startup rather than the first question.
     */
    static ToolCallback rulesTool(String storeFile, String voyageKey) {
        if (storeFile == null || storeFile.isBlank()) {
            return null;
        }
        return ClubRulesSearch.load(Path.of(storeFile),
                new VoyageEmbeddingModel(VoyageEmbeddingModel.URL, voyageKey, RULES_EMBEDDING_MODEL)).tool();
    }
}

package com.shiyuan.chat.springai;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.MessageAggregator;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.DefaultToolCallingManager;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.metadata.ToolMetadata;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;

import com.shiyuan.chat.ChatAssistant;
import com.shiyuan.chat.ChatExchangeDto;
import com.shiyuan.chat.ChatPricing;
import com.shiyuan.chat.ChatPrompt;
import com.shiyuan.chat.ChatRole;
import com.shiyuan.chat.QuestionLimits;
import com.shiyuan.chat.ChatUsage;
import com.shiyuan.chat.McpUnauthorizedException;
import com.shiyuan.chat.McpUnavailableException;
import com.shiyuan.chat.ModelUnavailableException;
import com.shiyuan.chat.PlayerRef;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * The club assistant written with Spring AI: a {@link ChatModel}, the member's MCP tools as
 * Spring AI tool callbacks, and Spring AI's "user-controlled tool execution" loop.
 *
 * <p>The loop is ours rather than {@code ChatClient}'s so the same limits hold as in
 * {@link ChatAssistant}: at most {@code maxToolCalls} tool calls and a deadline per question.
 */
public class SpringAiChatAssistant {

    /** A model to answer with, and the id it is priced by. */
    public record ModelChoice(Supplier<ChatModel> models, String id) {}

    private final ModelChoice memberModel;
    private final ModelChoice adminModel;
    private final ChatPricing pricing;
    private final QuestionLimits memberLimits;
    private final QuestionLimits adminLimits;
    private final String mcpUrl;
    private final Clock clock;
    private final ToolCallback rulesTool;

    public SpringAiChatAssistant(Supplier<ChatModel> models, ChatPricing pricing, String modelId, int maxToolCalls,
                                 String mcpUrl, Clock clock, Duration deadline) {
        this(models, pricing, modelId, new QuestionLimits(maxToolCalls, deadline),
                new QuestionLimits(maxToolCalls, deadline), mcpUrl, clock);
    }

    public SpringAiChatAssistant(Supplier<ChatModel> models, ChatPricing pricing, String modelId,
                                 QuestionLimits memberLimits, QuestionLimits adminLimits, String mcpUrl, Clock clock) {
        this(models, pricing, modelId, memberLimits, adminLimits, mcpUrl, clock, null);
    }

    /**
     * @param rulesTool the {@code search_club_rules} tool (RAG Stage 6), offered after the MCP tools; null when
     *                  the rule-book search isn't configured, and then nothing changes
     */
    public SpringAiChatAssistant(Supplier<ChatModel> models, ChatPricing pricing, String modelId,
                                 QuestionLimits memberLimits, QuestionLimits adminLimits, String mcpUrl, Clock clock,
                                 ToolCallback rulesTool) {
        this(new ModelChoice(models, modelId), new ModelChoice(models, modelId), pricing, memberLimits, adminLimits,
                mcpUrl, clock, rulesTool);
    }

    /** With one model for members and another for admins, who can change club data. */
    public SpringAiChatAssistant(ModelChoice memberModel, ModelChoice adminModel, ChatPricing pricing,
                                 QuestionLimits memberLimits, QuestionLimits adminLimits, String mcpUrl, Clock clock,
                                 ToolCallback rulesTool) {
        this.memberModel = memberModel;
        this.adminModel = adminModel;
        this.pricing = pricing;
        this.memberLimits = memberLimits;
        this.adminLimits = adminLimits;
        this.mcpUrl = mcpUrl;
        this.clock = clock;
        this.rulesTool = rulesTool;
    }

    /** As a {@link ChatRole#MEMBER}. */
    public String answer(String question, Optional<PlayerRef> me, List<ChatExchangeDto> history,
                         String accessToken, ChatUsage usage, LocalDate today) {
        return answer(question, me, history, accessToken, usage, today, ChatRole.MEMBER);
    }

    /** Without progress reports. */
    public String answer(String question, Optional<PlayerRef> me, List<ChatExchangeDto> history,
                         String accessToken, ChatUsage usage, LocalDate today, ChatRole role) {
        return answer(question, me, history, accessToken, usage, today, role, null);
    }

    /**
     * @param progress told, on the calling thread, of each lookup and each piece of Claude's text; null to have
     *                 Claude's replies whole
     * @param usage filled in as each model call completes; spend made before a failure stays in it
     * @throws ModelUnavailableException Claude failed, is not configured, or the deadline passed
     * @throws McpUnauthorizedException  the MCP server refused the member's token
     * @throws McpUnavailableException   the MCP server failed
     */
    public String answer(String question, Optional<PlayerRef> me, List<ChatExchangeDto> history,
                         String accessToken, ChatUsage usage, LocalDate today, ChatRole role,
                         ChatProgress progress) {
        ModelChoice choice = role == ChatRole.ADMIN ? adminModel : memberModel;
        ChatModel model = choice.models().get(); // before touching MCP: no key, no work
        QuestionLimits limits = role == ChatRole.ADMIN ? adminLimits : memberLimits;
        Instant giveUpAt = clock.instant().plus(limits.deadline());

        Changes changes = new Changes();
        try (McpToolsSession session = McpToolsSession.open(mcpUrl, accessToken)) {
            List<ToolCallback> offered = new ArrayList<>(session.toolCallbacks(() -> checkDeadline(giveUpAt, limits))
                    .stream()
                    // A member's model never hears of the admin_ tools.
                    .filter(cb -> role.mayUse(cb.getToolDefinition().name()))
                    .map(changes::watch)
                    .toList());
            if (rulesTool != null) {
                offered.add(new DeadlineChecked(rulesTool, () -> checkDeadline(giveUpAt, limits)));
            }
            // Spring AI 2: per-request options must be the model's own options type (the Anthropic model ignores a
            // generic ToolCallingChatOptions), so start from its defaults (model, max tokens, timeout) and add tools.
            ToolCallingChatOptions options = (ToolCallingChatOptions) ((ToolCallingChatOptions) model.getDefaultOptions())
                    .mutate()
                    .toolCallbacks(offered)
                    .build();
            ToolCallingManager tools = DefaultToolCallingManager.builder()
                    .toolExecutionExceptionProcessor(session.toolErrorProcessor())
                    // A tool the model names but was not offered: answer "not available", never call it.
                    .toolCallbackResolver(NotOffered::new)
                    // Spring AI 2: unknown names reach the resolver only with the fallback on.
                    .resolutionFallbackEnabled(true)
                    // Spring AI 2 adds its own call limits; this loop's limits (QuestionLimits) stay the only ones.
                    .unlimitedCallsPerTool()
                    .unlimitedTotalToolCalls()
                    .build();

            Prompt prompt = new Prompt(messages(question, me, history, today, role, rulesTool != null), options);
            try {
                return loop(model, choice.id(), prompt, options, tools, session, usage, role, limits, giveUpAt, changes, progress);
            } catch (ModelUnavailableException | McpUnavailableException | McpUnauthorizedException e) {
                // An admin stopped after changing something is told what was done, never "try again" --
                // resending would repeat it.
                if (!changes.any()) {
                    throw e;
                }
                return ChatAssistant.stopped(changes.done)
                        + (e instanceof McpUnauthorizedException ? " You will need to sign in again first." : "");
            }
        }
    }

    private String loop(ChatModel model, String modelId, Prompt prompt, ToolCallingChatOptions options, ToolCallingManager tools,
                        McpToolsSession session, ChatUsage usage, ChatRole role, QuestionLimits limits,
                        Instant giveUpAt, Changes changes, ChatProgress progress) {
            int toolCalls = 0;
            while (true) {
                checkDeadline(giveUpAt, limits);
                ChatResponse response = call(model, prompt, progress);
                record(response, modelId, usage);

                String finish = finishReason(response);
                if ("refusal".equalsIgnoreCase(finish)) {
                    return ChatAssistant.CANNOT_HELP;
                }
                if (!response.hasToolCalls()) {
                    String text = text(response);
                    return text.isBlank() ? ChatAssistant.CANNOT_HELP : text.trim();
                }
                int requested = toolCallCount(response);
                // A reply cut off by max_tokens may carry a half-written tool call: never run it.
                if ("max_tokens".equalsIgnoreCase(finish) || toolCalls + requested > limits.maxToolCalls()) {
                    return role == ChatRole.ADMIN ? ChatAssistant.stopped(changes.done) : ChatAssistant.TOO_MANY_LOOKUPS;
                }

                checkDeadline(giveUpAt, limits);
                if (progress != null) {
                    String tool = firstTool(response);
                    progress.status(ChatStatus.forTool(role.mayUse(tool) ? tool : ""));
                }
                ToolExecutionResult result;
                try {
                    result = tools.executeToolCalls(prompt, response);
                } catch (McpUnauthorizedException | McpUnavailableException | ModelUnavailableException e) {
                    throw e;
                } catch (RuntimeException e) {
                    throw session.translate(e);
                }
                toolCalls += requested;
                recordTools(response, options, usage);
                prompt = new Prompt(result.conversationHistory(), options);
            }
    }

    /** Records the tools that just ran; a name the model asked for without being offered never ran. */
    private static void recordTools(ChatResponse response, ToolCallingChatOptions options, ChatUsage usage) {
        java.util.Set<String> offered = new java.util.HashSet<>(options.getToolCallbacks().stream()
                .map(cb -> cb.getToolDefinition().name()).toList());
        for (Generation g : response.getResults()) {
            for (AssistantMessage.ToolCall call : g.getOutput().getToolCalls()) {
                if (offered.contains(call.name())) {
                    usage.addTool(call.name());
                }
            }
        }
    }

    /** What an admin's question has changed so far, noted as each admin_ tool returns: a later one may fail. */
    private static final class Changes {
        final List<String> done = new ArrayList<>();
        private boolean uncertain;

        /** True if something was changed, or may have been. */
        boolean any() {
            return uncertain || !done.isEmpty();
        }

        ToolCallback watch(ToolCallback tool) {
            return tool.getToolDefinition().name().startsWith(ChatRole.ADMIN_TOOL_PREFIX)
                    ? new Watched(tool, this) : tool;
        }

        private String note(Supplier<String> call) {
            String result;
            try {
                result = call.get();
            } catch (ModelUnavailableException e) {
                throw e; // out of time, before the call was made
            } catch (RuntimeException e) {
                uncertain = true; // it may have been made all the same
                throw e;
            }
            String text = plainText(result);
            if (ChatAssistant.isChange(text)) {
                done.add(ChatAssistant.firstSentence(text));
            }
            return result;
        }
    }

    private record Watched(ToolCallback tool, Changes changes) implements ToolCallback {
        @Override
        public ToolDefinition getToolDefinition() {
            return tool.getToolDefinition();
        }

        @Override
        public ToolMetadata getToolMetadata() {
            return tool.getToolMetadata();
        }

        @Override
        public String call(String input) {
            return changes.note(() -> tool.call(input));
        }

        @Override
        public String call(String input, ToolContext context) {
            return changes.note(() -> tool.call(input, context));
        }
    }

    /** Spring AI's MCP callback returns the tool's content list as JSON; take its text back out. */
    static String plainText(String responseData) {
        if (responseData == null) {
            return "";
        }
        String data = responseData.strip();
        if (!data.startsWith("[") && !data.startsWith("{")) {
            return data;
        }
        try {
            com.fasterxml.jackson.databind.JsonNode node = JSON.readTree(data);
            StringBuilder text = new StringBuilder();
            for (com.fasterxml.jackson.databind.JsonNode item : node.isArray() ? node : List.of(node)) {
                if (item.path("text").isTextual()) {
                    text.append(item.path("text").asText());
                }
            }
            return text.length() > 0 ? text.toString() : data;
        } catch (Exception notJson) {
            return data;
        }
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    private static List<Message> messages(String question, Optional<PlayerRef> me,
                                          List<ChatExchangeDto> history, LocalDate today, ChatRole role,
                                          boolean rulesTool) {
        List<Message> messages = new ArrayList<>();
        messages.add(new SystemMessage(ChatPrompt.system(me, today, role, rulesTool)));
        for (ChatExchangeDto past : history) {
            messages.add(new UserMessage(past.question()));
            messages.add(new AssistantMessage(past.answer()));
        }
        messages.add(new UserMessage(question));
        return messages;
    }

    private static ChatResponse call(ChatModel model, Prompt prompt, ChatProgress progress) {
        try {
            return progress == null ? model.call(prompt) : stream(model, prompt, progress);
        } catch (ModelUnavailableException e) {
            throw e;
        } catch (RuntimeException e) {
            // Spring AI's messages can echo the request; keep only the type.
            throw new ModelUnavailableException("model call failed: " + e.getClass().getSimpleName());
        }
    }

    /** Reports Claude's text as it arrives, then returns the whole reply, as {@code call} would. */
    private static ChatResponse stream(ChatModel model, Prompt prompt, ChatProgress progress) {
        AtomicReference<ChatResponse> whole = new AtomicReference<>();
        // The limit is on the whole stream: text that keeps trickling in must not outrun it.
        Flux<ChatResponse> pieces = new MessageAggregator().aggregate(model.stream(prompt), whole::set)
                .takeUntilOther(Mono.delay(SpringAiModels.READ_TIMEOUT)
                        .flatMap(x -> Mono.error(new TimeoutException())));
        Usage used = null;
        for (ChatResponse piece : pieces.toIterable()) {
            Usage u = piece.getMetadata() == null ? null : piece.getMetadata().getUsage();
            if (u != null && u.getPromptTokens() != null && u.getPromptTokens() > 0) {
                used = u;
            }
            String text = text(piece);
            if (!text.isEmpty()) {
                progress.text(text);
            }
        }
        ChatResponse reply = whole.get();
        // A connection dropped midway looks like a normal end; only a finished reply says why it stopped.
        if (reply == null || finishReason(reply).isEmpty()) {
            throw new IllegalStateException("unfinished stream");
        }
        // The aggregator drops the prompt-cache counts, which the price depends on.
        return new ChatResponse(reply.getResults(), ChatResponseMetadata.builder().usage(used).build());
    }

    private void record(ChatResponse response, String modelId, ChatUsage usage) {
        Usage u = response.getMetadata() == null ? null : response.getMetadata().getUsage();
        long in = u == null || u.getPromptTokens() == null ? 0 : u.getPromptTokens();
        long out = u == null || u.getCompletionTokens() == null ? 0 : u.getCompletionTokens();
        // Spring AI's prompt tokens include cached input, which has its own prices.
        long written = u == null || u.getCacheWriteInputTokens() == null ? 0 : u.getCacheWriteInputTokens();
        long read = u == null || u.getCacheReadInputTokens() == null ? 0 : u.getCacheReadInputTokens();
        usage.add(in, out, pricing.cost(modelId, in - written - read, written, read, out));
    }

    // Spring AI's Anthropic model can split one reply across several generations (text in one,
    // tool calls in another), so read all of them, not just getResult().

    private static String text(ChatResponse response) {
        StringBuilder text = new StringBuilder();
        for (Generation g : response.getResults()) {
            String t = g.getOutput().getText();
            if (t != null) {
                text.append(t);
            }
        }
        return text.toString();
    }

    private static String firstTool(ChatResponse response) {
        return response.getResults().stream().flatMap(g -> g.getOutput().getToolCalls().stream())
                .map(AssistantMessage.ToolCall::name).findFirst().orElse("");
    }

    private static int toolCallCount(ChatResponse response) {
        int n = 0;
        for (Generation g : response.getResults()) {
            n += g.getOutput().getToolCalls().size();
        }
        return n;
    }

    private static String finishReason(ChatResponse response) {
        for (Generation g : response.getResults()) {
            String f = g.getMetadata() == null ? null : g.getMetadata().getFinishReason();
            if (f != null && !f.isBlank()) {
                return f;
            }
        }
        return "";
    }

    private void checkDeadline(Instant giveUpAt, QuestionLimits limits) {
        if (!clock.instant().isBefore(giveUpAt)) {
            throw new ModelUnavailableException("question deadline of " + limits.deadline().toSeconds() + " s passed");
        }
    }

    /** A local tool with the question's deadline checked before each call, as the MCP tools have. */
    private record DeadlineChecked(ToolCallback delegate, Runnable beforeEachCall) implements ToolCallback {
        @Override
        public ToolDefinition getToolDefinition() {
            return delegate.getToolDefinition();
        }

        @Override
        public String call(String toolInput) {
            beforeEachCall.run();
            return delegate.call(toolInput);
        }
    }

    /** Stands in for a tool the model named without being offered it; never reaches MCP. */
    private record NotOffered(String name) implements ToolCallback {
        @Override
        public ToolDefinition getToolDefinition() {
            return DefaultToolDefinition.builder().name(name).description("").inputSchema("{}").build();
        }

        @Override
        public String call(String toolInput) {
            return ChatAssistant.NOT_OFFERED;
        }
    }
}

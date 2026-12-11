package com.shiyuan.controller;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.shiyuan.chat.ChatAssistant;
import com.shiyuan.chat.ChatBudget;
import com.shiyuan.chat.ChatExchangeDto;
import com.shiyuan.chat.ChatHistoryService;
import com.shiyuan.chat.ChatLimits;
import com.shiyuan.chat.ChatRole;
import com.shiyuan.chat.ChatUsage;
import com.shiyuan.chat.McpUnauthorizedException;
import com.shiyuan.chat.McpUnavailableException;
import com.shiyuan.chat.MemberTokenProvider;
import com.shiyuan.chat.ModelUnavailableException;
import com.shiyuan.chat.PlayerRef;
import com.shiyuan.chat.PlayerResolver;
import com.shiyuan.chat.SignInRequiredException;
import com.shiyuan.chat.springai.SpringAiChatAssistant;
import com.shiyuan.dto.ChatRequest;
import com.shiyuan.dto.ChatResponse;

import tools.jackson.databind.json.JsonMapper;

/**
 * The club assistant, Spring AI edition. Same flow as {@link ChatController} — length check,
 * budget, daily limit, answer, history, spend, refunds — and the same shared budget, daily count
 * and history; only the assistant differs. History is read through {@code GET /webapi/chat/history}.
 *
 * <p>JSON only (CSRF is off app-wide; a cross-site JSON post needs a CORS preflight), signed-in
 * members only ({@code /webapi/chat/**}). Logs one line per question; never the question, the
 * answer, an email or a token.
 */
@RestController
public class SpringAiChatController {

    private static final Logger log = LoggerFactory.getLogger(SpringAiChatController.class);

    private final ChatBudget budget;
    private final ChatLimits limits;
    private final PlayerResolver players;
    private final MemberTokenProvider tokens;
    private final SpringAiChatAssistant assistant;
    private final ChatHistoryService history;
    private final Clock clock;
    private final JsonMapper json;

    public SpringAiChatController(ChatBudget budget, ChatLimits limits, PlayerResolver players,
                                  MemberTokenProvider tokens, SpringAiChatAssistant assistant,
                                  ChatHistoryService history, Clock chatClock, JsonMapper json) {
        this.budget = budget;
        this.limits = limits;
        this.players = players;
        this.tokens = tokens;
        this.assistant = assistant;
        this.history = history;
        this.clock = chatClock;
        this.json = json;
    }

    /** The whole answer in one reply. */
    @PostMapping(path = "/webapi/chat/spring", consumes = MediaType.APPLICATION_JSON_VALUE,
                 produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ChatResponse> ask(@RequestBody ChatRequest body, Authentication auth,
                                            @AuthenticationPrincipal OidcUser member,
                                            HttpServletRequest request, HttpServletResponse response) {
        return answer(body, auth, member, request, response, null);
    }

    /**
     * The same, as a stream of events while the answer is written ({@link ChatEvents}). What is refused before the
     * assistant starts is an ordinary JSON reply, as above.
     */
    @PostMapping(path = "/webapi/chat/spring/stream", consumes = MediaType.APPLICATION_JSON_VALUE,
                 produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ChatResponse> askStream(@RequestBody ChatRequest body, Authentication auth,
                                                  @AuthenticationPrincipal OidcUser member,
                                                  HttpServletRequest request, HttpServletResponse response) {
        ChatEvents events = new ChatEvents(response, json);
        ResponseEntity<ChatResponse> reply = answer(body, auth, member, request, response, events);
        if (!events.isOpen()) {
            return reply;
        }
        ChatResponse ending = reply.getBody();
        if (ending.answer() != null) {
            events.done(ending);
        } else {
            events.refusal(ending);
        }
        return null; // already written
    }

    /** @param events where to stream the answer; null to only return it */
    private ResponseEntity<ChatResponse> answer(ChatRequest body, Authentication auth, OidcUser member,
                                                HttpServletRequest request, HttpServletResponse response,
                                                ChatEvents events) {
        long start = System.nanoTime();
        String impl = events == null ? "springai" : "springai-stream";
        String question = body == null || body.question() == null ? "" : body.question().trim();
        if (question.isEmpty() || question.length() > ChatController.MAX_QUESTION) {
            return ResponseEntity.badRequest().body(ChatResponse.refusal("invalid",
                    "Please ask a question of at most " + ChatController.MAX_QUESTION + " characters."));
        }
        String sub = member.getSubject();

        if (budget.exhausted()) {
            log.info("chat impl={} sub={} outcome=budget", impl, sub);
            return ResponseEntity.ok(ChatResponse.refusal("budget",
                    "The club assistant is resting until next month."));
        }
        if (!limits.tryConsume(sub)) {
            log.info("chat impl={} sub={} outcome=daily_limit", impl, sub);
            return ResponseEntity.ok(ChatResponse.refusal("daily_limit",
                    "You've reached today's limit of questions. Please try again tomorrow."));
        }

        ChatUsage usage = new ChatUsage();
        String outcome = "error";
        try {
            Optional<PlayerRef> me = players.resolve(member);
            // May renew the token and store it in the session, so it must come before anything is streamed.
            String accessToken = tokens.accessToken(auth, request, response);
            List<ChatExchangeDto> recent = history.recent(sub);
            LocalDate today = LocalDate.now(clock);
            ChatRole role = ChatRole.of(member);
            if (events != null) {
                events.open();
                events.status("thinking…");
            }
            String answer = events == null
                    ? assistant.answer(question, me, recent, accessToken, usage, today, role)
                    : assistant.answer(question, me, recent, accessToken, usage, today, role, events);
            keep(events, "history", () -> history.save(sub, question, answer));
            outcome = "answered";
            return ResponseEntity.ok(ChatResponse.answer(answer, usage.toolNames()));
        } catch (SignInRequiredException e) {
            outcome = "signin:" + e.getMessage();
            return signInAgain(sub, events);
        } catch (McpUnauthorizedException e) {
            outcome = "signin:mcp " + e.getMessage();
            return signInAgain(sub, events);
        } catch (ModelUnavailableException | McpUnavailableException e) {
            outcome = "unavailable:" + e.getMessage();
            return unavailable(sub, events);
        } catch (RuntimeException e) {
            if (events == null || !events.isOpen()) {
                throw e;
            }
            // Too late for an error page: the stream must end with something the member can read.
            outcome = "error:" + e.getClass().getSimpleName();
            boolean changed = usage.toolNames().stream().anyMatch(t -> t.startsWith(ChatRole.ADMIN_TOOL_PREFIX));
            ResponseEntity<ChatResponse> sorry = unavailable(sub, events);
            return changed ? ResponseEntity.ok(ChatResponse.refusal("unavailable", ChatAssistant.ADMIN_STOPPED)) : sorry;
        } finally {
            if (usage.inputTokens() > 0 || usage.outputTokens() > 0) {
                keep(events, "spend", () -> budget.record(usage.cost(), usage.inputTokens(), usage.outputTokens()));
            }
            String first = events != null && events.firstTextMillis().isPresent()
                    ? " firstMs=" + events.firstTextMillis().getAsLong() : "";
            log.info("chat impl={} sub={} outcome={} in={} out={} cost={} tools={}{} totalMs={}", impl, sub, outcome,
                    usage.inputTokens(), usage.outputTokens(), usage.cost().toPlainString(), usage.toolNames(), first,
                    (System.nanoTime() - start) / 1_000_000);
        }
    }

    /** Once streaming, a record that cannot be kept must not cost the member the rest of their answer. */
    private static void keep(ChatEvents events, String what, Runnable record) {
        try {
            record.run();
        } catch (RuntimeException e) {
            if (events == null || !events.isOpen()) {
                throw e;
            }
            log.warn("chat {} not saved: {}", what, e.getClass().getSimpleName());
        }
    }

    private ResponseEntity<ChatResponse> unavailable(String sub, ChatEvents events) {
        keep(events, "refund", () -> limits.refund(sub));
        return ResponseEntity.ok(ChatResponse.refusal("unavailable",
                "The club assistant can't answer right now. Please try again in a few minutes."));
    }

    private ResponseEntity<ChatResponse> signInAgain(String sub, ChatEvents events) {
        keep(events, "refund", () -> limits.refund(sub));
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(ChatResponse.refusal("signin", "Please sign in again to use the club assistant."));
    }
}

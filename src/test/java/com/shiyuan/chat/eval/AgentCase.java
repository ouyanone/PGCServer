package com.shiyuan.chat.eval;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * One agent-eval question and what a good run of it looks like.
 *
 * @param category rules, live, mixed, not_covered, general, off_topic
 * @param mustCall tools that must be among those that ran
 * @param mustNotCall tools that must not run
 * @param facts regexes (case-insensitive) the answer must contain
 * @param expect answer, not_covered or decline
 */
public record AgentCase(String id, String category, String lang, String question, List<String> mustCall,
                        List<String> mustNotCall, List<String> facts, String expect) {

    public AgentCase {
        mustCall = mustCall == null ? List.of() : List.copyOf(mustCall);
        mustNotCall = mustNotCall == null ? List.of() : List.copyOf(mustNotCall);
        facts = facts == null ? List.of() : List.copyOf(facts);
    }

    public static List<AgentCase> load(String resource) {
        try (InputStream in = AgentCase.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("missing test resource " + resource);
            }
            return new ObjectMapper().readValue(in, new TypeReference<List<AgentCase>>() { });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}

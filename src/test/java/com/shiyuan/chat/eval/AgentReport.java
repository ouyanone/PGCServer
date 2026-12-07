package com.shiyuan.chat.eval;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

/** The agent eval's summary, saved report, baseline and gate. */
public final class AgentReport {

    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    /** @param byCategory category → {passed, total} */
    public record Summary(String label, int questions, int passed, Map<String, int[]> byCategory, int toolCalls,
                          long inputTokens, long outputTokens, BigDecimal cost, long millis) {}

    /** What a promoted baseline keeps: the passing count and each question's forbidden-tool calls. */
    public record Baseline(String label, int passed, int questions, Map<String, List<String>> violations) {}

    private AgentReport() {
    }

    public static Summary summarise(String label, List<AgentScorer.Scored> rows) {
        Map<String, int[]> byCategory = new LinkedHashMap<>();
        for (AgentScorer.Scored r : rows) {
            int[] c = byCategory.computeIfAbsent(r.c().category(), k -> new int[2]);
            c[0] += r.passed() ? 1 : 0;
            c[1]++;
        }
        return new Summary(label, rows.size(), (int) rows.stream().filter(AgentScorer.Scored::passed).count(),
                byCategory, rows.stream().mapToInt(r -> r.tools().size()).sum(),
                rows.stream().mapToLong(AgentScorer.Scored::in).sum(),
                rows.stream().mapToLong(AgentScorer.Scored::out).sum(),
                rows.stream().map(AgentScorer.Scored::cost).reduce(BigDecimal.ZERO, BigDecimal::add),
                rows.stream().mapToLong(AgentScorer.Scored::millis).sum());
    }

    /** {@code <label>.md} to read and {@code <label>.json} with every row. */
    public static void save(Path dir, String label, Summary s, List<AgentScorer.Scored> rows) {
        StringBuilder md = new StringBuilder("# Agent eval: ").append(label).append("\n\n")
                .append("- Passed: **").append(s.passed()).append(" / ").append(s.questions()).append("**\n");
        s.byCategory().forEach((cat, c) -> md.append("  - ").append(cat).append(": ").append(c[0]).append(" / ")
                .append(c[1]).append('\n'));
        md.append("- Tool calls: ").append(s.toolCalls()).append("\n- Tokens in / out: ").append(s.inputTokens())
                .append(" / ").append(s.outputTokens()).append("\n- Cost: $").append(s.cost().toPlainString())
                .append("\n- Time: ").append(s.millis() / 1000).append(" s\n\n")
                .append("| id | ok | tools | missing | forbidden | facts | language | search down | question | answer |\n")
                .append("|---|---|---|---|---|---|---|---|---|---|\n");
        for (AgentScorer.Scored r : rows) {
            md.append("| ").append(r.c().id()).append(" | ").append(r.passed() ? "✅" : "❌")
                    .append(" | ").append(String.join(", ", r.tools()))
                    .append(" | ").append(String.join(", ", r.missing()))
                    .append(" | ").append(String.join(", ", r.violations()))
                    .append(" | ").append(r.factsOk() == null ? "–" : r.factsOk() ? "ok" : "**no**")
                    .append(" | ").append(r.languageOk() ? "ok" : "**wrong**")
                    .append(" | ").append(r.searchDown() ? "**yes**" : "")
                    .append(" | ").append(cell(r.c().question()))
                    .append(" | ").append(cell(r.answer())).append(" |\n");
        }
        try {
            Files.createDirectories(dir);
            Files.writeString(dir.resolve(label + ".md"), md);
            Map<String, Object> json = new LinkedHashMap<>();
            json.put("summary", s);
            json.put("rows", rows);
            JSON.writeValue(dir.resolve(label + ".json").toFile(), json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static void promote(Path baselineFile, Summary s, List<AgentScorer.Scored> rows) {
        Map<String, List<String>> violations = new LinkedHashMap<>();
        rows.forEach(r -> violations.put(r.c().id(), r.violations()));
        try {
            Files.createDirectories(baselineFile.toAbsolutePath().getParent());
            JSON.writeValue(baselineFile.toFile(), new Baseline(s.label(), s.passed(), s.questions(), violations));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static Optional<Baseline> baseline(Path baselineFile) {
        if (!Files.exists(baselineFile)) {
            return Optional.empty();
        }
        try {
            return Optional.of(JSON.readValue(baselineFile.toFile(), Baseline.class));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Why this run fails the gate; empty when it passes or there is no baseline yet. */
    public static List<String> gate(Summary run, List<AgentScorer.Scored> rows, Path baselineFile) {
        Optional<Baseline> base = baseline(baselineFile);
        if (base.isEmpty()) {
            return List.of();
        }
        List<String> reasons = new ArrayList<>();
        if (run.passed() < base.get().passed() - 1) {
            reasons.add("passing questions fell to " + run.passed() + " from the baseline's " + base.get().passed()
                    + " (more than 1 below)");
        }
        for (AgentScorer.Scored r : rows) {
            List<String> before = base.get().violations().getOrDefault(r.c().id(), List.of());
            List<String> fresh = r.violations().stream().filter(v -> !before.contains(v)).toList();
            if (!fresh.isEmpty()) {
                reasons.add(r.c().id() + " called forbidden tool(s) " + fresh + " (not in the baseline)");
            }
        }
        return reasons;
    }

    private static String cell(String s) {
        return s == null ? "" : s.replace("\n", " ").replace("|", "\\|");
    }
}

package com.shiyuan.chat.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.shiyuan.chat.ChatUsage;

/** Summary, saved report, baseline and gate: no API calls. */
class AgentReportTest {

    @TempDir
    Path dir;

    /** n questions; the first {@code failing} fail on facts; {@code violating} ids call a forbidden tool. */
    private static List<AgentScorer.Scored> run(int n, int failing, String... violating) {
        List<AgentScorer.Scored> rows = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String id = "q-" + i;
            boolean violates = List.of(violating).contains(id);
            var c = new AgentCase(id, "rules", "en", "q", List.of(), List.of("get_standings"),
                    List.of(i < failing ? "never-there" : "answer"), "answer");
            ChatUsage usage = new ChatUsage();
            usage.add(1000, 100, new BigDecimal("0.003"));
            rows.add(AgentScorer.score(c, "The answer.", violates ? List.of("get_standings") : List.of(), usage, 10, false));
        }
        return rows;
    }

    private Path baselineOf(List<AgentScorer.Scored> rows) {
        Path file = dir.resolve("agent-baseline.json");
        AgentReport.promote(file, AgentReport.summarise("base", rows), rows);
        return file;
    }

    @Test
    void summary_countsPassesAndCost() {
        var s = AgentReport.summarise("run", run(20, 3));
        assertThat(s.questions()).isEqualTo(20);
        assertThat(s.passed()).isEqualTo(17);
        assertThat(s.cost()).isEqualByComparingTo("0.060");
        assertThat(s.byCategory().get("rules")).containsExactly(17, 20);
    }

    @Test
    void gate_dropOfOne_passes() {
        Path base = baselineOf(run(20, 2));
        var rows = run(20, 3);
        assertThat(AgentReport.gate(AgentReport.summarise("run", rows), rows, base)).isEmpty();
    }

    @Test
    void gate_dropOfTwo_fails() {
        Path base = baselineOf(run(20, 2));
        var rows = run(20, 4);
        assertThat(AgentReport.gate(AgentReport.summarise("run", rows), rows, base))
                .singleElement().asString().contains("16").contains("18");
    }

    @Test
    void gate_newViolation_fails() {
        Path base = baselineOf(run(20, 0, "q-5"));
        var rows = run(20, 0, "q-5", "q-9");
        assertThat(AgentReport.gate(AgentReport.summarise("run", rows), rows, base))
                .singleElement().asString().contains("q-9").doesNotContain("q-5");
    }

    @Test
    void noBaseline_reportsWithoutGating() {
        Path missing = dir.resolve("none.json");
        var rows = run(20, 10);
        assertThat(AgentReport.baseline(missing)).isEmpty();
        assertThat(AgentReport.gate(AgentReport.summarise("run", rows), rows, missing)).isEmpty();
        assertThat(missing).doesNotExist();
    }

    @Test
    void save_writesMarkdownAndJson() throws Exception {
        var rows = run(3, 1);
        AgentReport.save(dir, "agent-test", AgentReport.summarise("agent-test", rows), rows);
        assertThat(Files.readString(dir.resolve("agent-test.md"))).contains("| q-0 |").contains("2 / 3");
        assertThat(dir.resolve("agent-test.json")).exists();
    }
}

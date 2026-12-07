package com.shiyuan.chat.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;

import com.shiyuan.chat.springai.McpToolsSession;

/** The stand-in MCP server, through the same MCP client the assistant uses. Localhost only: not an eval test. */
class EvalMcpServerTest {

    private final EvalMcpServer server;
    private final McpToolsSession session;
    private final Map<String, ToolCallback> tools;

    EvalMcpServerTest() throws Exception {
        server = new EvalMcpServer();
        session = McpToolsSession.open(server.url(), "dummy-token");
        tools = session.toolCallbacks().stream()
                .collect(Collectors.toMap(cb -> cb.getToolDefinition().name(), Function.identity()));
    }

    @AfterEach
    void stop() {
        session.close();
        server.close();
    }

    @Test
    void toolsList_isTheFourteenRealTools() {
        assertThat(tools.keySet()).hasSize(14)
                .contains("get_standings", "get_player_score_history", "find_player", "get_event_groups")
                .noneMatch(n -> n.startsWith("admin_"));
        assertThat(tools.get("find_player").getToolDefinition().inputSchema()).contains("\"name\"");
    }

    @Test
    void toolsCall_returnsDataFile() {
        assertThat(tools.get("get_standings").call("{\"limit\":5}")).contains("Sam Rivera").contains("Wei Lin");
    }

    @Test
    void findPlayer_byName() {
        assertThat(tools.get("find_player").call("{\"name\":\"Jordan Park\"}")).contains("103");
        assertThat(tools.get("find_player").call("{\"name\":\"nobody\"}")).doesNotContain("playerId");
    }

    @Test
    void scoreHistory_byPlayerId() {
        assertThat(tools.get("get_player_score_history").call("{\"playerId\":101}")).contains("\\\"birdies\\\":7");
        assertThat(tools.get("get_player_score_history").call("{\"playerId\":105}")).contains("No rounds");
    }

    @Test
    void unknownData_isErrorResult() {
        // get_event_groups has no data file: the MCP result is an error, which the client throws on.
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> tools.get("get_event_groups").call("{\"eventId\":2003}"))
                .hasMessageContaining("No fixed data");
    }

    @Test
    void calls_areRecorded() {
        tools.get("get_standings").call("{}");
        tools.get("list_events").call("{}");
        assertThat(server.calledTools()).isEqualTo(List.of("get_standings", "list_events"));
    }
}

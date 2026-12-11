package com.shiyuan.chat.springai;

import com.shiyuan.chat.ChatRole;

/** What a member is told while a tool runs. */
final class ChatStatus {

    private ChatStatus() {}

    static String forTool(String tool) {
        if (tool.startsWith(ChatRole.ADMIN_TOOL_PREFIX)) {
            return "Updating the club's records…";
        }
        return switch (tool) {
            case "get_standings", "get_tournament_totals" -> "Checking standings…";
            case "find_player", "list_players", "get_player_profile" -> "Looking up players…";
            case "get_player_score_history", "get_event_scores" -> "Checking scores…";
            case "list_events", "get_event_groups", "list_tournaments", "list_seasons", "list_courses" ->
                    "Checking events…";
            case "get_event_rewards" -> "Checking rewards…";
            case "get_club_news" -> "Reading club news…";
            case "search_club_rules" -> "Reading the club rules…";
            default -> "Looking that up…";
        };
    }
}

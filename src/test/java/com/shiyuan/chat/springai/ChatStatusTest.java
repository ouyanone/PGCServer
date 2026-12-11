package com.shiyuan.chat.springai;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ChatStatusTest {

    @ParameterizedTest
    @CsvSource(quoteCharacter = '"', value = {
            "get_standings,Checking standings…", "get_tournament_totals,Checking standings…",
            "find_player,Looking up players…", "list_players,Looking up players…",
            "get_player_profile,Looking up players…",
            "get_player_score_history,Checking scores…", "get_event_scores,Checking scores…",
            "list_events,Checking events…", "get_event_groups,Checking events…", "list_tournaments,Checking events…",
            "list_seasons,Checking events…", "list_courses,Checking events…",
            "get_event_rewards,Checking rewards…", "get_club_news,Reading club news…",
            "search_club_rules,Reading the club rules…",
            "admin_create_event,Updating the club's records…", "something_new,Looking that up…"})
    void everyTool_hasAStatus(String tool, String status) {
        assertThat(ChatStatus.forTool(tool)).isEqualTo(status);
    }
}

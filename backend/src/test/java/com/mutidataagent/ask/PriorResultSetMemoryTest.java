package com.mutidataagent.ask;

import com.mutidataagent.nl2sql.Nl2SqlResponse;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * General prior-result-set memory: follow-ups like 「刚刚找出来的那10个」
 * must bind to the concrete entities from the previous SQL rows,
 * never reinterpret as a fresh ORDER BY … LIMIT ranking.
 */
class PriorResultSetMemoryTest {

    @Test
    void turnSummarizerStoresSmallMultiRowEntityNames() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String name : List.of("AC/DC", "Accept", "Aerosmith", "Alanis Morissette", "Alice In Chains",
                "Antônio Carlos Jobim", "Apocalyptica", "Audioslave", "BackBeat", "Billy Cobham")) {
            rows.add(Map.of("Name", name));
        }
        Nl2SqlResponse sql = new Nl2SqlResponse(
                "q", "select Name from Artist limit 10", rows, 10, 1, null, List.of("Artist"), List.of(), null, null);
        ConversationTurn turn = TurnSummarizer.summarize(
                "艺术家有哪些，从表中找出10个",
                "艺术家有哪些，从表中找出10个",
                Map.of(),
                responseWith(sql));
        assertThat(turn.resultEntities()).hasSize(10);
        assertThat(turn.resultEntities().get(0)).isEqualTo("AC/DC");
        assertThat(turn.resultEntities()).contains("Billy Cobham");
    }

    @Test
    void turnSummarizerSkipsSingleAggregateRow() {
        Nl2SqlResponse sql = new Nl2SqlResponse(
                "q", "select count(*) as c from Artist",
                List.of(Map.of("c", 275)), 1, 1, null, List.of("Artist"), List.of(), null, null);
        ConversationTurn turn = TurnSummarizer.summarize("艺术家有多少人", "艺术家有多少人", Map.of(), responseWith(sql));
        assertThat(turn.resultEntities()).isEmpty();
    }

    @Test
    void followUpJustFoundThoseTenBindsToStoredNamesNotTopNRanking() {
        ConversationTurn previous = listedArtistsTurn();
        String resolved = FollowUpResolver.resolve(
                "我说是你刚刚找出来的那10个艺术家共有多少个作品",
                List.of(previous));
        assertThat(resolved).contains("AC/DC");
        assertThat(resolved).contains("Billy Cobham");
        assertThat(resolved).contains("禁止重新");
        assertThat(resolved).contains("专辑");
        assertThat(resolved).doesNotContain("ORDER BY album_count");
        // Must not collapse to a vague「这些艺术家」without names.
        assertThat(resolved).contains("共10个");
    }

    @Test
    void pluralTheyAfterListedSetAlsoBindsNames() {
        ConversationTurn previous = listedArtistsTurn();
        String resolved = FollowUpResolver.resolve("他们有多少作品", List.of(previous));
        assertThat(resolved).contains("AC/DC");
        assertThat(resolved).contains("IN 上述名单");
    }

    @Test
    void refersToPriorResultSetDetectsCommonPhrases() {
        assertThat(FollowUpResolver.refersToPriorResultSet("我说是你刚刚找出来的那10个艺术家共有多少个作品")).isTrue();
        assertThat(FollowUpResolver.refersToPriorResultSet("上面那10个一共多少张专辑")).isTrue();
        assertThat(FollowUpResolver.refersToPriorResultSet("一共有多少位艺术家？")).isFalse();
    }

    @Test
    void contextIncludesPriorResultSetLine() {
        String ctx = FollowUpResolver.context(List.of(listedArtistsTurn()));
        assertThat(ctx).contains("上一轮结果集");
        assertThat(ctx).contains("AC/DC");
    }

    private static ConversationTurn listedArtistsTurn() {
        List<String> names = List.of(
                "AC/DC", "Accept", "Aerosmith", "Alanis Morissette", "Alice In Chains",
                "Antônio Carlos Jobim", "Apocalyptica", "Audioslave", "BackBeat", "Billy Cobham");
        return new ConversationTurn(
                "艺术家有哪些，从表中找出10个",
                "艺术家有哪些，从表中找出10个",
                Map.of("对象", "艺术家"),
                "Name=AC/DC，共10行",
                null,
                "AC/DC",
                "person",
                names);
    }

    private static AskResponse responseWith(Nl2SqlResponse sql) {
        return new AskResponse("q", null, null, 1, "ok", sql, List.of(), List.of(), null, null, null);
    }
}

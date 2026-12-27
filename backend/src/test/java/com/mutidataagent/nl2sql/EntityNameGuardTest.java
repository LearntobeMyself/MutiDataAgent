package com.mutidataagent.nl2sql;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 「哪位艺术家」这类身份问题必须带回名称列，否则回答只剩数字，
 * 下一轮「他是谁」就无指代可承接。
 */
class EntityNameGuardTest {

    @Test
    void flagsAggregateOnlyAnswerToIdentityQuestion() {
        String sql = "SELECT COUNT(DISTINCT ArtistId) AS total_artists, "
                + "MAX(album_count) AS max_albums FROM "
                + "(SELECT ArtistId, COUNT(*) AS album_count FROM Album GROUP BY ArtistId) t";
        assertThat(EntityNameGuard.missingName("其中拥有最多作品的是哪位艺术家", sql)).isTrue();
    }

    @Test
    void acceptsNameColumnNextToMetric() {
        String sql = "SELECT Artist.Name, COUNT(*) AS c FROM Artist "
                + "JOIN Album ON Album.ArtistId = Artist.ArtistId "
                + "GROUP BY Artist.ArtistId, Artist.Name ORDER BY c DESC LIMIT 1";
        assertThat(EntityNameGuard.missingName("其中拥有最多作品的是哪位艺术家", sql)).isFalse();
    }

    @Test
    void acceptsTitleColumnForAlbumQuestions() {
        String sql = "SELECT Title, COUNT(*) AS c FROM Track t JOIN Album a ON a.AlbumId = t.AlbumId "
                + "GROUP BY a.AlbumId, a.Title ORDER BY c DESC LIMIT 1";
        assertThat(EntityNameGuard.missingName("哪个专辑的曲目最多", sql)).isFalse();
    }

    @Test
    void ignoresQuestionsThatAlreadyPinTheEntityInWhere() {
        String sql = "SELECT COUNT(*) FROM Album al JOIN Artist ar ON ar.ArtistId = al.ArtistId "
                + "WHERE ar.Name = 'Iron Maiden'";
        assertThat(EntityNameGuard.missingName("Iron Maiden 有多少张专辑", sql)).isFalse();
    }

    @Test
    void ignoresPureCountQuestions() {
        assertThat(EntityNameGuard.missingName("艺术家有多少位", "SELECT COUNT(*) FROM Artist")).isFalse();
    }
}

package com.mutidataagent.nl2sql;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PerformerBindingTest {

    @Test
    void performerNameOnComposerIsRejected() {
        assertThat(PerformerBinding.misbinds(
                "AC/DC 有多少首曲目",
                "SELECT COUNT(*) FROM Track WHERE Composer = 'AC/DC'")).isTrue();
        assertThat(PerformerBinding.misbinds(
                "Metallica 有几首歌",
                "SELECT COUNT(*) FROM Track WHERE Composer LIKE '%Metallica%'")).isTrue();
    }

    @Test
    void composerQuestionAndArtistFilterStay() {
        assertThat(PerformerBinding.misbinds(
                "AC/DC 作曲的曲目有多少",
                "SELECT COUNT(*) FROM Track WHERE Composer = 'AC/DC'")).isFalse();
        assertThat(PerformerBinding.misbinds(
                "AC/DC 有多少首曲目",
                "SELECT COUNT(*) FROM Track JOIN Album ON Track.AlbumId = Album.AlbumId "
                        + "JOIN Artist ON Album.ArtistId = Artist.ArtistId WHERE Artist.Name = 'AC/DC'")).isFalse();
    }

    @Test
    void composerEqualityIsRewrittenOntoTheArtistName() {
        String repaired = PerformerBinding.repair(
                "SELECT COUNT(*) FROM Track WHERE Composer = 'AC/DC'");
        assertThat(repaired).contains("Artist.Name = 'AC/DC'");
        assertThat(repaired).contains("JOIN Album ON Track.AlbumId = Album.AlbumId");
        assertThat(repaired).contains("JOIN Artist ON Album.ArtistId = Artist.ArtistId");
        assertThat(repaired).doesNotContain("Composer");
        assertThat(PerformerBinding.misbinds("AC/DC 有多少首曲目", repaired)).isFalse();
        SqlGuardResult guarded = new SqlGuard(100).inspect(repaired, java.util.Set.of("Track", "Album", "Artist"));
        assertThat(guarded.accepted()).isTrue();
    }
}

package com.mutidataagent.nl2sql;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SqlIntentQualityTest {

    @Test
    void rawInvoiceLineSampleDoesNotSatisfySongPurchaseMetric() {
        assertThat(SqlIntentQuality.isLazy(
                "发票明细里的歌曲购买数量是多少？",
                "SELECT Quantity FROM InvoiceLine LIMIT 100")).isTrue();
    }

    @Test
    void perTrackAggregatedQuantityKeepsTheRequestedDimension() {
        assertThat(SqlIntentQuality.isLazy(
                "发票明细里的歌曲购买数量是多少？",
                """
                SELECT t.Name, SUM(il.Quantity) AS PurchasedQuantity
                FROM InvoiceLine il
                JOIN Track t ON t.TrackId = il.TrackId
                GROUP BY t.TrackId, t.Name
                """)).isFalse();
    }

    @Test
    void unrelatedQueriesAreNotConstrainedByTheSpecialMetricShape() {
        assertThat(SqlIntentQuality.isLazy(
                "发票明细的数量是多少？",
                "SELECT COUNT(*) FROM InvoiceLine")).isFalse();
    }

    @Test
    void albumTotalMustNotBeBrokenDownPerArtist() {
        assertThat(SqlIntentQuality.isGlobalTotalBrokenDown(
                "所有艺术家的专辑总数",
                """
                SELECT ar.Name, COUNT(al.AlbumId) AS AlbumCount
                FROM Artist ar
                LEFT JOIN Album al ON al.ArtistId = ar.ArtistId
                GROUP BY ar.ArtistId, ar.Name
                """)).isTrue();
        assertThat(SqlIntentQuality.isLazy(
                "所有艺术家的专辑总数",
                "SELECT COUNT(*) AS TotalAlbums FROM Album")).isFalse();
    }

    @Test
    void customerTotalAndTrackAltogetherAreGlobal() {
        assertThat(SqlIntentQuality.isGlobalTotalBrokenDown(
                "客户总数是多少",
                "SELECT Country, COUNT(*) FROM Customer GROUP BY Country")).isTrue();
        assertThat(SqlIntentQuality.isGlobalTotalBrokenDown(
                "曲目一共有多少",
                "SELECT COUNT(*) FROM Track")).isFalse();
        assertThat(SqlIntentQuality.isGlobalTotalBrokenDown(
                "发票合计有多少张",
                "SELECT BillingCountry, COUNT(*) FROM Invoice GROUP BY BillingCountry")).isTrue();
    }

    @Test
    void englishInTotalIsGlobalButPerArtistIsNot() {
        assertThat(SqlIntentQuality.isGlobalTotalBrokenDown(
                "total number of albums",
                "SELECT ArtistId, COUNT(*) FROM Album GROUP BY ArtistId")).isTrue();
        assertThat(SqlIntentQuality.isGlobalTotalBrokenDown(
                "各艺术家的专辑数",
                "SELECT ArtistId, COUNT(*) FROM Album GROUP BY ArtistId")).isFalse();
        assertThat(SqlIntentQuality.asksPerEntityBreakdown("每个客户的发票数")).isTrue();
    }

    @Test
    void followUpTotalPhraseIsGlobal() {
        assertThat(SqlIntentQuality.asksGlobalTotal("总共有多少个")).isTrue();
        assertThat(SqlIntentQuality.asksGlobalTotal("一共多少")).isTrue();
        assertThat(SqlIntentQuality.isGlobalTotalBrokenDown(
                "这些艺术家的专辑总共有多少个",
                "SELECT Name, COUNT(*) FROM Artist a JOIN Album al ON al.ArtistId=a.ArtistId GROUP BY a.ArtistId, a.Name"
        )).isTrue();
    }
}

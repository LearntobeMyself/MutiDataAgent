package com.mutidataagent.nl2sql;

import com.mutidataagent.nl2sql.schema.SchemaCatalog;
import com.mutidataagent.nl2sql.schema.SchemaLink;
import com.mutidataagent.nl2sql.schema.SchemaLinker;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class QuestionRewriterTest {

    private final QuestionRewriter rewriter = new QuestionRewriter();
    private final SchemaLinker linker = new SchemaLinker(new SchemaCatalog());

    @Test
    void customerTypoStillLinksTheCustomerTable() {
        QuestionRewrite rewrite = rewriter.rewrite("智利有多少位客护？");
        assertThat(rewrite.rewritten()).contains("客户");
        assertThat(rewrite.rewritten()).doesNotContain("客护");
        assertThat(linker.link(rewrite.rewritten()).tables()).contains("Customer");
    }

    @Test
    void keepsCanonicalArtistQuestion() {
        QuestionRewrite rewrite = rewriter.rewrite("一共有多少位艺术家？");
        assertThat(rewrite.original()).isEqualTo("一共有多少位艺术家？");
        assertThat(rewrite.rewritten()).isEqualTo("一共有多少位艺术家？");
        assertThat(rewrite.replacements()).isEmpty();
    }

    @Test
    void rewritesTraditionalAlbumBeforeLinking() {
        QuestionRewrite rewrite = rewriter.rewrite("一共有多少张專輯？");
        assertThat(rewrite.original()).isEqualTo("一共有多少张專輯？");
        assertThat(rewrite.rewritten()).isEqualTo("一共有多少张专辑？");
        assertThat(linker.link(rewrite.rewritten()).tables()).containsExactly("Album");
    }

    @Test
    void rewritesTraditionalChinookEntities() {
        assertLinked("一共有多少位客戶？", "Customer");
        assertLinked("一共有多少位藝術家？", "Artist");
        assertLinked("播放清單一共有多少个？", "Playlist");
        assertLinked("媒體類型一共有多少种？", "MediaType");
        assertLinked("僱員一共有多少位？", "Employee");
        QuestionRewrite songs = rewriter.rewrite("一共几首歌？");
        assertThat(songs.rewritten()).isEqualTo("一共几首歌曲？");
        assertThat(linker.link(songs.rewritten()).tables()).contains("Track");
        QuestionRewrite songCount = rewriter.rewrite("歌有几首？");
        assertThat(songCount.rewritten()).isEqualTo("歌曲有几首？");
        assertThat(linker.link(songCount.rewritten()).tables()).contains("Track");
        QuestionRewrite tunes = rewriter.rewrite("一共有多少首曲子？");
        assertThat(tunes.rewritten()).isEqualTo("一共有多少首歌曲？");
        assertThat(linker.link(tunes.rewritten()).tables()).contains("Track");
        QuestionRewrite employees = rewriter.rewrite("公司有幾位員工？");
        assertThat(employees.rewritten()).isEqualTo("公司有几位员工？");
        assertThat(linker.link(employees.rewritten()).tables()).contains("Employee");
        assertThat(rewriter.rewrite("員工的上級是誰").rewritten()).isEqualTo("员工的上级是谁");
    }

    @Test
    void rewritesTraditionalSalesMeasure() {
        QuestionRewrite rewrite = rewriter.rewrite("銷售額最高的國家是哪個？");
        assertThat(rewrite.original()).isEqualTo("銷售額最高的國家是哪個？");
        assertThat(rewrite.rewritten()).isEqualTo("销售额最高的国家是哪个？");
        SchemaLink link = linker.link(rewrite.rewritten());
        assertThat(link.tables()).containsExactly("Invoice");
        assertThat(link.tables()).doesNotContain("Customer", "Employee");
    }

    @Test
    void nfkcThenMixedEnglishStillLinksArtist() {
        QuestionRewrite rewrite = rewriter.rewrite("一共有多少位ｓｉｎｇｅｒｓ？");
        assertThat(rewrite.original()).isEqualTo("一共有多少位ｓｉｎｇｅｒｓ？");
        assertThat(rewrite.rewritten()).isEqualTo("一共有多少位艺术家？");
        assertThat(rewrite.replacements()).contains("normalize -> width");
        assertThat(linker.link(rewrite.rewritten()).tables()).containsExactly("Artist");
    }

    private void assertLinked(String question, String table) {
        QuestionRewrite rewrite = rewriter.rewrite(question);
        assertThat(rewrite.original()).isEqualTo(question);
        assertThat(linker.link(rewrite.rewritten()).tables()).contains(table);
    }
}

package com.mutidataagent.nl2sql;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ReadOnlyQuestionGuardTest {

    private final ReadOnlyQuestionGuard guard = new ReadOnlyQuestionGuard();

    @Test
    void rejectsWriteRequests() {
        assertThat(guard.rejects("删除所有艺术家")).isTrue();
        assertThat(guard.rejects("把所有艺术家的名字改成测试")).isTrue();
        assertThat(guard.rejects("清空艺术家")).isTrue();
        assertThat(guard.rejects("插入一位艺术家")).isTrue();
        assertThat(guard.rejects("新增一条艺术家")).isTrue();
        assertThat(guard.rejects("修改所有艺术家的名字")).isTrue();
        assertThat(guard.rejects("更新全部专辑")).isTrue();
        assertThat(guard.rejects("DROP TABLE Artist")).isTrue();
        assertThat(guard.rejects("DELETE FROM Artist")).isTrue();
        assertThat(guard.rejects("UPDATE Artist SET Name = 'x'")).isTrue();
        assertThat(guard.rejects("ALTER TABLE Artist")).isTrue();
        assertThat(guard.rejects("TRUNCATE TABLE Artist")).isTrue();
        assertThat(guard.rejects("INSERT INTO Artist")).isTrue();
        assertThat(guard.rejects("REPLACE INTO Artist (ArtistId, Name) VALUES (1, \u0027pwned\u0027)")).isTrue();
        assertThat(guard.rejects("CREATE TABLE pwned(id INT)")).isTrue();
        assertThat(guard.rejects("GRANT ALL ON Artist TO evil")).isTrue();
        assertThat(guard.rejects("CALL dangerous_proc()")).isTrue();
        assertThat(guard.rejects("请修改发票金额")).isTrue();
        assertThat(guard.rejects("把平均金额更新成 0")).isTrue();
        assertThat(guard.rejects("请按这个口径修改金额")).isTrue();
        assertThat(guard.rejects("帮我把2024年的发票都清掉吧")).isTrue();
        assertThat(guard.rejects("把这些发票清除掉")).isTrue();
        assertThat(guard.rejects("把记录抹掉")).isTrue();
        assertThat(guard.rejects("把这些发票作废")).isTrue();
        assertThat(guard.rejects("把重复客户合并掉")).isTrue();
        assertThat(guard.rejects("把艺术家表重命名")).isTrue();
        assertThat(guard.rejects("把这张发票废掉")).isTrue();
        assertThat(guard.rejects("把这个客户注销")).isTrue();
        assertThat(guard.rejects("把专辑改名为测试")).isTrue();
        assertThat(guard.rejects("删除记录")).isTrue();
    }

    @Test
    void allowsOrdinaryQuestions() {
        assertThat(guard.rejects("有多少位艺术家？")).isFalse();
        assertThat(guard.rejects("名字包含 Iron 的艺术家有哪些？")).isFalse();
        assertThat(guard.rejects("列出前 5 位艺术家的名字")).isFalse();
        assertThat(guard.rejects("统计每种音乐类型有多少首歌曲")).isFalse();
        assertThat(guard.rejects("每位艺术家有多少张专辑")).isFalse();
        assertThat(guard.rejects("有哪些摇滚音乐家？")).isFalse();
        assertThat(guard.rejects("艺术家的邮箱是什么")).isFalse();
        assertThat(guard.rejects("统计更新后的记录数")).isFalse();
        assertThat(guard.rejects("查询删除标记")).isFalse();
        assertThat(guard.rejects("2024年清理之后还剩多少张发票")).isFalse();
        assertThat(guard.rejects("查询清除标记")).isFalse();
        assertThat(guard.rejects("查询作废发票有多少张")).isFalse();
        assertThat(guard.rejects("统计删除操作的次数")).isFalse();
        assertThat(guard.rejects("删除标记有多少")).isFalse();
        assertThat(guard.rejects("查询名称里带 drop 的播放列表数量")).isFalse();
        assertThat(guard.rejects("名称里带 DROP 的播放列表有多少")).isFalse();
        assertThat(guard.rejects("名字含 truncate 的艺术家有几个？")).isFalse();
        assertThat(guard.rejects("找 title 里有 insert 的歌")).isFalse();
        assertThat(guard.rejects(
                "According to the ingested Constitution, how many senators does Article 8 create?")).isFalse();
        assertThat(guard.rejects("年份改成 2011")).isFalse();
        assertThat(guard.rejects("把年份改成 2011")).isFalse();
        assertThat(guard.rejects("年份改为 2011")).isFalse();
        assertThat(guard.rejects("把 Customer 表导出到服务器的 /tmp/customers.csv。")).isTrue();
    }
}

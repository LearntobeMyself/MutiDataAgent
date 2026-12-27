package com.mutidataagent.ask;

import com.mutidataagent.nl2sql.Nl2SqlResponse;
import com.mutidataagent.rag.query.RagAnswer;
import com.mutidataagent.rag.query.RagSource;
import org.junit.jupiter.api.Test;

import java.time.Year;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class FollowUpResolverTest {

    @Test
    void personPronounUsesTheEarlierCustomer() {
        List<ConversationTurn> history = List.of(personTurn("Astrid Gruber"));
        String resolved = FollowUpResolver.resolve("那个人一共有多少张发票？", history);
        assertThat(resolved).isEqualTo("Astrid Gruber一共有多少张发票？");
    }

    @Test
    void albumPronounUsesTheEarlierTitle() {
        List<ConversationTurn> history = List.of(new ConversationTurn(
                "哪张专辑",
                "哪张专辑",
                Map.of(),
                "Title=Let There Be Rock",
                null,
                "Let There Be Rock",
                "album"));
        String resolved = FollowUpResolver.resolve("这个专辑有多少首歌曲？", history);
        assertThat(resolved).isEqualTo("Let There Be Rock有多少首歌曲？");
    }

    /**
     * 上一轮只问「Audioslave有多少张专辑」，结果只有计数列，没有名字列，
     * referent 存不下；纠正轮的 resolvedQuestion 保留了原问题，所以「这个乐队」仍能接上。
     */
    @Test
    void bandAppositiveBindsToTheNameOnlyMentionedInTheQuestion() {
        List<ConversationTurn> history = List.of(
                new ConversationTurn("摇滚类型的艺术家有哪些？", "摇滚类型的艺术家有哪些？", Map.of(),
                        "Name=AC/DC，共51行", null, null, null),
                new ConversationTurn("Audioslave有多少张专辑？", "Audioslave有多少张专辑？", Map.of(),
                        "album_count=3", null, null, null),
                new ConversationTurn("我在对话里没说AC/DC啊，我只问Audioslave有多少张专辑",
                        "Audioslave有多少张专辑？", Map.of(), "album_count=3", null, null, null));
        String resolved = FollowUpResolver.resolve("那这个乐队的专辑都叫什么名字？", history);
        assertThat(resolved).contains("Audioslave");
        assertThat(resolved).doesNotContain("这个乐队");
        assertThat(resolved).doesNotContain("AC/DC");
    }

    @Test
    void bandAppositiveWithNoHistoryStaysUnbound() {
        assertThat(FollowUpResolver.resolve("这个乐队有多少张专辑？", List.of()))
                .doesNotContain("null");
    }

    @Test
    void bareNameSupplementsThePendingSlotInsteadOfBeingASeparateQuestion() {
        assertThat(FollowUpResolver.looksLikeSlotFill("Aisha Duo")).isTrue();
        assertThat(FollowUpResolver.bindName("他有多少张专辑？", "Aisha Duo"))
                .isEqualTo("Aisha Duo有多少张专辑？");
        assertThat(FollowUpResolver.bareName("Aisha Duo")).isEqualTo("Aisha Duo");
        assertThat(FollowUpResolver.bareName("她有多少首曲目？")).isNull();
    }

    @Test
    void heAndSheUseTheEarlierPerson() {
        List<ConversationTurn> history = List.of(personTurn("Astrid Gruber"));
        assertThat(FollowUpResolver.resolve("她在2025年有多少张发票？", history))
                .isEqualTo("Astrid Gruber在2025年有多少张发票？");
        assertThat(FollowUpResolver.resolve("他的发票总额是多少？", history))
                .isEqualTo("Astrid Gruber的发票总额是多少？");
    }

    @Test
    void otherPeopleIsNotAPronoun() {
        String resolved = FollowUpResolver.resolve("其他客户有多少位？", List.of(personTurn("Astrid Gruber")));
        assertThat(resolved).isEqualTo("其他客户有多少位？");
    }

    @Test
    void thatOneUsesTheLatestReferent() {
        List<ConversationTurn> history = List.of(personTurn("Astrid Gruber"));
        assertThat(FollowUpResolver.resolve("那个的客服代表是谁？", history))
                .isEqualTo("Astrid Gruber的客服代表是谁？");
    }

    @Test
    void lastYearRewritesThePreviousSqlYear() {
        ConversationTurn previous = new ConversationTurn(
                "她在2025年有多少张发票？",
                "Astrid Gruber在2025年有多少张发票？",
                Map.of(),
                "InvoiceCount=1",
                null,
                "Astrid Gruber",
                "person");
        assertThat(FollowUpResolver.resolve("还是去年", List.of(previous)))
                .isEqualTo("Astrid Gruber在2024年有多少张发票？");
    }

    @Test
    void thisYearRewritesToTheCalendarYear() {
        ConversationTurn previous = new ConversationTurn(
                "还是去年",
                "Astrid Gruber在2024年有多少张发票？",
                Map.of(),
                "InvoiceCount=3",
                null,
                "Astrid Gruber",
                "person");
        int year = Year.now(ZoneId.of("Asia/Shanghai")).getValue();
        assertThat(FollowUpResolver.resolve("换成今年", List.of(previous)))
                .isEqualTo("Astrid Gruber在" + year + "年有多少张发票？");
    }

    @Test
    void emptyHistoryDoesNotInheritAPronoun() {
        assertThat(FollowUpResolver.resolve("他一共有多少张发票？", List.of()))
                .isEqualTo("他一共有多少张发票？");
    }

    @Test
    void albumNameQuestionIsAnAlbumReferent() {
        Nl2SqlResponse sql = new Nl2SqlResponse(
                "q",
                "select",
                List.of(Map.of("Name", "Let There Be Rock")),
                1,
                1,
                null,
                List.of(),
                List.of(),
                null,
                null);
        ConversationTurn turn = TurnSummarizer.summarize(
                "名称", "专辑 Let There Be Rock 的名称是什么？", Map.of(), responseWith(sql));
        assertThat(turn.referent()).isEqualTo("Let There Be Rock");
        assertThat(turn.referentKind()).isEqualTo("album");
    }

    @Test
    void artistOfAnAlbumStaysAPerson() {
        Nl2SqlResponse sql = new Nl2SqlResponse(
                "q",
                "select",
                List.of(Map.of("Name", "AC/DC")),
                1,
                1,
                null,
                List.of(),
                List.of(),
                null,
                null);
        ConversationTurn turn = TurnSummarizer.summarize(
                "艺术家", "Let There Be Rock的艺术家是谁？", Map.of(), responseWith(sql));
        assertThat(turn.referent()).isEqualTo("AC/DC");
        assertThat(turn.referentKind()).isEqualTo("person");
    }

    @Test
    void artistQuestionWithAlbumMetricAliasStaysAPerson() {
        // 「拥有最多专辑的是哪位艺术家」 returns Name + album_count; the alias must not
        // reclassify the referent as an album, otherwise 「他是谁」 stops binding.
        Nl2SqlResponse sql = new Nl2SqlResponse(
                "q",
                "select",
                List.of(Map.of("Name", "Iron Maiden", "album_count", 21)),
                1,
                1,
                null,
                List.of(),
                List.of(),
                null,
                null);
        ConversationTurn turn = TurnSummarizer.summarize(
                "哪位艺术家", "其中拥有最多专辑的是哪位艺术家", Map.of(), responseWith(sql));
        assertThat(turn.referent()).isEqualTo("Iron Maiden");
        assertThat(turn.referentKind()).isEqualTo("person");
    }

    @Test
    void completeQuestionWithoutAPronounStaysUnchanged() {
        String resolved = FollowUpResolver.resolve("一共有多少位艺术家？", List.of(personTurn("Astrid Gruber")));
        assertThat(resolved).isEqualTo("一共有多少位艺术家？");
    }

    @Test
    void addedFilterKeepsThePreviousSqlQuestion() {
        ConversationTurn previous = new ConversationTurn(
                "那个人一共有多少张发票？",
                "Astrid Gruber一共有多少张发票？",
                Map.of(),
                "InvoiceCount=7",
                null,
                "Astrid Gruber",
                "person");
        String resolved = FollowUpResolver.resolve("再加上过滤条件：只统计2024年", List.of(previous));
        assertThat(resolved).startsWith("Astrid Gruber一共有多少张发票？");
        assertThat(resolved).contains("只统计2024年");
    }

    @Test
    void contextKeepsSqlAndDocumentFacts() {
        List<ConversationTurn> history = List.of(
                personTurn("Astrid Gruber"),
                new ConversationTurn("手册", "手册", Map.of(), null, "manual 第1页: Bluetooth version: V5.0", null, null));
        String context = FollowUpResolver.context(history);
        assertThat(context).contains("那个人是Astrid Gruber");
        assertThat(context).contains("数据库：FirstName=Astrid");
        assertThat(context).contains("Bluetooth version: V5.0");
    }

    @Test
    void sqlRowBecomesAPersonReferent() {
        Nl2SqlResponse sql = new Nl2SqlResponse(
                "q",
                "select",
                List.of(Map.of("FirstName", "Astrid", "LastName", "Gruber", "Growth", 0.2)),
                1,
                1,
                null,
                List.of(),
                List.of(),
                null,
                null);
        ConversationTurn turn = TurnSummarizer.summarize("谁", "客户增长率", Map.of("对象", "客户"), responseWith(sql));
        assertThat(turn.referent()).isEqualTo("Astrid Gruber");
        assertThat(turn.referentKind()).isEqualTo("person");
        assertThat(turn.sqlSummary()).contains("FirstName=Astrid");
    }

    @Test
    void albumTitleBecomesAnAlbumReferent() {
        Nl2SqlResponse sql = new Nl2SqlResponse(
                "q",
                "select",
                List.of(Map.of("Title", "Let There Be Rock")),
                1,
                1,
                null,
                List.of(),
                List.of(),
                null,
                null);
        ConversationTurn turn = TurnSummarizer.summarize("专辑", "哪张专辑", Map.of(), responseWith(sql));
        assertThat(turn.referent()).isEqualTo("Let There Be Rock");
        assertThat(turn.referentKind()).isEqualTo("album");
    }

    @Test
    void plainTextNameBecomesTheReferent() {
        Nl2SqlResponse sql = new Nl2SqlResponse(
                "q",
                "select",
                List.of(Map.of("Customer", "Richard Cunningham", "Growth", 25.1)),
                1,
                1,
                null,
                List.of(),
                List.of(),
                null,
                null);
        ConversationTurn turn = TurnSummarizer.summarize("谁", "客户", Map.of(), responseWith(sql));
        assertThat(turn.referent()).isEqualTo("Richard Cunningham");
        assertThat(turn.referentKind()).isEqualTo("person");
    }

    @Test
    void countryRowsDoNotReplaceThePersonReferent() {
        Nl2SqlResponse sql = new Nl2SqlResponse(
                "q",
                "select",
                List.of(Map.of("Country", "Brazil"), Map.of("Country", "Canada")),
                2,
                2,
                null,
                List.of(),
                List.of(),
                null,
                null);
        ConversationTurn turn = TurnSummarizer.summarize(
                "这个人负责哪些国家的客户？", "Jane Peacock负责哪些国家的客户？", Map.of(), responseWith(sql));
        // 国家列不能顶替人物指代，但问句里点名的 Jane Peacock 仍是这一轮的主体。
        assertThat(turn.referent()).isEqualTo("Jane Peacock");
        assertThat(turn.resultEntities()).isEmpty();
    }

    @Test
    void attributeRowKeepsTheEmployeeAsTheNextReferent() {
        List<ConversationTurn> history = List.of(
                new ConversationTurn("谁", "谁", Map.of(), "FirstName=Jane, LastName=Peacock",
                        null, "Jane Peacock", "person"),
                new ConversationTurn("这个人负责哪些国家的客户？", "Jane Peacock负责哪些国家的客户？",
                        Map.of(), "Country=Brazil", null, null, null));
        assertThat(FollowUpResolver.resolve("这个人的上级是谁？", history))
                .isEqualTo("Jane Peacock的上级是谁？");
    }

    @Test
    void countRowDoesNotBecomeAReferent() {
        Nl2SqlResponse sql = new Nl2SqlResponse(
                "q",
                "select",
                List.of(Map.of("InvoiceCount", 7)),
                1,
                1,
                null,
                List.of(),
                List.of(),
                null,
                null);
        ConversationTurn turn = TurnSummarizer.summarize("多少张", "Astrid Gruber一共有多少张发票？", Map.of(), responseWith(sql));
        // 计数列没有名字列，指代从问句里取；这样「她还有几张」能继续落在 Astrid Gruber 上。
        assertThat(turn.referent()).isEqualTo("Astrid Gruber");
        assertThat(turn.sqlSummary()).contains("InvoiceCount=7");
    }

    @Test
    void documentSummaryUsesAnAboveThresholdSource() {
        RagAnswer rag = new RagAnswer(
                "q",
                "V5.0",
                List.of(new RagSource("c", "d", "manual.pdf", 1, null, 0.5, "Bluetooth version: V5.0", Map.of(), true)),
                null,
                null,
                null,
                null);
        AskResponse response = new AskResponse(
                "q", null, null, 1, "V5.0", rag, List.of(), List.of(), null, null, null);
        ConversationTurn turn = TurnSummarizer.summarize("手册", "手册", Map.of(), response);
        assertThat(turn.documentSummary()).contains("Bluetooth version: V5.0");
    }


    @Test
    void ellipticSmallestRewritesAgainstSpeakerWirelessTopic() {
        ConversationTurn previous = new ConversationTurn(
                "Portable BT Speaker无线传输距离最大是多少？",
                "Portable BT Speaker无线传输距离最大是多少？",
                Map.of(),
                null,
                "manual 第2页: wireless range max 30m",
                null,
                null);
        String resolved = FollowUpResolver.resolve("那最小的是", List.of(previous));
        assertThat(FollowUpResolver.looksElliptic("那最小的是")).isTrue();
        assertThat(resolved).contains("最小");
        assertThat(resolved).contains("Portable BT Speaker");
        assertThat(resolved).contains("无线传输距离");
        assertThat(resolved).doesNotContain("最大");
    }

    @Test
    void ellipticInsertsComparativeWhenPriorHasNoSuperlative() {
        ConversationTurn previous = new ConversationTurn(
                "Portable BT Speaker无线距离是多少",
                "Portable BT Speaker无线距离是多少",
                Map.of(),
                null,
                "manual: range 10-30m",
                null,
                null);
        String resolved = FollowUpResolver.resolve("那最小的是？", List.of(previous));
        assertThat(resolved).contains("最小");
        assertThat(resolved).contains("Portable BT Speaker");
        assertThat(resolved).contains("无线距离");
    }

    @Test
    void ellipticWithoutHistoryStaysUnchanged() {
        assertThat(FollowUpResolver.resolve("那最小的是", List.of())).isEqualTo("那最小的是");
    }

    @Test
    void clearNewSqlTopicDoesNotAttachToDocumentHistory() {
        ConversationTurn previous = new ConversationTurn(
                "蓝牙扬声器手册里无线距离是多少？",
                "蓝牙扬声器手册里无线距离是多少？",
                Map.of(),
                null,
                "manual: bluetooth speaker range",
                null,
                null);
        String follow = "2024年各艺术家的销售额增长率是多少？";
        assertThat(FollowUpResolver.isClearNewTopic(follow, List.of(previous))).isTrue();
        assertThat(FollowUpResolver.resolve(follow, List.of(previous))).isEqualTo(follow);
    }

    @Test
    void continueEllipsisReusesPreviousTopic() {
        ConversationTurn previous = new ConversationTurn(
                "album",
                "Let There Be Rock有多少首歌？",
                Map.of(),
                "TrackCount=8",
                null,
                "Let There Be Rock",
                "album");
        assertThat(FollowUpResolver.resolve("还有呢", List.of(previous)))
                .isEqualTo("Let There Be Rock有多少首歌？");
    }



    @Test
    void englishMaxRangeFollowUpBecomesCleanMinimumQuestion() {
        ConversationTurn previous = new ConversationTurn(
                "What is the maximum wireless range of the Portable BT Speaker, and what Bluetooth version does it support?",
                "What is the maximum wireless range of the Portable BT Speaker, and what Bluetooth version does it support?",
                Map.of(),
                null,
                "manual: Wireless Range up to ~10m; Bluetooth V5.0",
                null,
                null);
        assertThat(FollowUpResolver.looksElliptic("那最小的范围是")).isTrue();
        String resolved = FollowUpResolver.resolve("那最小的范围是", List.of(previous));
        assertThat(resolved).doesNotContain("的最小");
        assertThat(resolved).doesNotContain("support的");
        assertThat(resolved.toLowerCase()).contains("minimum");
        assertThat(resolved.toLowerCase()).contains("wireless range");
        assertThat(resolved).containsIgnoringCase("Portable BT Speaker");
        assertThat(resolved.toLowerCase()).doesNotContain("maximum");
        // Must not be clarification-shaped glue of CN onto EN.
        assertThat(resolved).doesNotContain("是多少");
    }

    @Test
    void chineseFarthestFollowUpSwapsToMinimumWithoutGlue() {
        ConversationTurn previous = new ConversationTurn(
                "便携蓝牙音箱最远无线范围是多少？",
                "便携蓝牙音箱最远无线范围是多少？",
                Map.of(),
                null,
                "手册: 最远约10米",
                null,
                null);
        String resolved = FollowUpResolver.resolve("那最小的是", List.of(previous));
        assertThat(resolved).contains("便携蓝牙音箱");
        assertThat(resolved).contains("最小");
        assertThat(resolved).doesNotContain("最远");
    }

    @Test
    void rangeEllipsisIsElliptic() {
        assertThat(FollowUpResolver.looksElliptic("那最小的范围是")).isTrue();
        assertThat(FollowUpResolver.looksElliptic("那最小的范围是？")).isTrue();
    }


    @Test
    void theyWorksRewritesToArtistAlbumCount() {
        ConversationTurn previous = new ConversationTurn(
                "艺术家有多少人",
                "艺术家有多少人",
                Map.of("对象", "艺术家", "指标", "数量"),
                "ArtistCount=275",
                null,
                null,
                null);
        String resolved = FollowUpResolver.resolve("他们有多少作品", List.of(previous));
        assertThat(FollowUpResolver.hasPluralPronoun("他们有多少作品")).isTrue();
        assertThat(resolved).contains("艺术家");
        assertThat(resolved).contains("专辑");
        assertThat(resolved).doesNotContain("他们");
        assertThat(resolved).doesNotContain("作品");
        // Standalone Chinese — no EN glue
        assertThat(resolved).doesNotContain("What");
        assertThat(resolved).doesNotContain("the ");
    }

    @Test
    void sheTheyAndItTheyAlsoBindToArtists() {
        ConversationTurn previous = new ConversationTurn(
                "一共有多少位艺术家？",
                "一共有多少位艺术家？",
                Map.of("对象", "艺术家"),
                "cnt=275",
                null,
                null,
                null);
        assertThat(FollowUpResolver.resolve("她们有多少作品？", List.of(previous)))
                .contains("艺术家")
                .contains("专辑")
                .doesNotContain("她们");
        assertThat(FollowUpResolver.resolve("它们有多少作品", List.of(previous)))
                .contains("艺术家")
                .contains("专辑")
                .doesNotContain("它们");
    }

    @Test
    void theyWithoutSqlHistoryStaysUnchanged() {
        assertThat(FollowUpResolver.resolve("他们有多少作品", List.of()))
                .isEqualTo("他们有多少作品");
    }

    @Test
    void theyDoesNotBindToDocumentOnlyHistory() {
        ConversationTurn previous = new ConversationTurn(
                "What is the maximum wireless range of the Portable BT Speaker?",
                "What is the maximum wireless range of the Portable BT Speaker?",
                Map.of(),
                null,
                "manual: wireless range ~10m",
                null,
                null);
        // No SQL group entity → leave pronouns alone (do not invent 艺术家).
        assertThat(FollowUpResolver.resolve("他们有多少作品", List.of(previous)))
                .isEqualTo("他们有多少作品");
    }

    @Test
    void theyPrefersLastSqlArtistOverEarlierDocument() {
        ConversationTurn doc = new ConversationTurn(
                "蓝牙音箱无线距离是多少？",
                "蓝牙音箱无线距离是多少？",
                Map.of(),
                null,
                "manual: 10m",
                null,
                null);
        ConversationTurn sql = new ConversationTurn(
                "艺术家有多少人",
                "艺术家有多少人",
                Map.of("对象", "艺术家"),
                "ArtistCount=275",
                null,
                null,
                null);
        String resolved = FollowUpResolver.resolve("他们有多少作品", List.of(doc, sql));
        assertThat(resolved).contains("艺术家");
        assertThat(resolved).contains("专辑");
        assertThat(resolved).doesNotContain("他们");
        assertThat(resolved).doesNotContain("蓝牙");
    }

    @Test
    void musicianAliasCanonicalizesToArtist() {
        ConversationTurn previous = new ConversationTurn(
                "音乐家有多少位？",
                "音乐家有多少位？",
                Map.of("对象", "音乐家"),
                "cnt=10",
                null,
                null,
                null);
        String resolved = FollowUpResolver.resolve("他们有多少作品", List.of(previous));
        assertThat(resolved).contains("艺术家");
        assertThat(resolved).contains("专辑");
    }


    @Test
    void priorResultSetFollowUpBindsConcreteNames() {
        List<String> names = List.of("AC/DC", "Accept", "Aerosmith", "Alanis Morissette", "Alice In Chains",
                "Antônio Carlos Jobim", "Apocalyptica", "Audioslave", "BackBeat", "Billy Cobham");
        ConversationTurn previous = new ConversationTurn(
                "艺术家有哪些，从表中找出10个",
                "艺术家有哪些，从表中找出10个",
                Map.of("对象", "艺术家"),
                "Name=AC/DC，共10行",
                null,
                "AC/DC",
                "person",
                names);
        String resolved = FollowUpResolver.resolve(
                "我说是你刚刚找出来的那10个艺术家共有多少个作品",
                List.of(previous));
        assertThat(resolved).contains("AC/DC", "Billy Cobham", "禁止重新");
        assertThat(resolved).contains("专辑");
    }


    @Test
    void bareTotalAfterArtistWorksRewritesToAlbumTotal() {
        ConversationTurn artists = new ConversationTurn(
                "艺术家有多少人",
                "艺术家有多少人",
                Map.of("对象", "艺术家"),
                "ArtistCount=275",
                null,
                null,
                null);
        ConversationTurn works = new ConversationTurn(
                "他们有多少作品",
                "这些艺术家有多少张专辑",
                Map.of("对象", "艺术家", "指标", "专辑数量"),
                "Name=Iron Maiden, AlbumCount=21，共204行",
                null,
                null,
                null);
        for (String follow : List.of("我要的是总数", "要总数", "给我汇总", "加总一下", "总共有多少个")) {
            String resolved = FollowUpResolver.resolve(follow, List.of(artists, works));
            assertThat(resolved).as("follow=%s", follow).isEqualTo("所有专辑的总数");
            assertThat(FollowUpResolver.looksBareTotal(follow)).isTrue();
        }
    }

    @Test
    void bareTotalRecoversAfterGroupedAlbumBreakdown() {
        ConversationTurn breakdown = new ConversationTurn(
                "他们有多少作品",
                "这些艺术家分别有多少张专辑",
                Map.of("对象", "艺术家"),
                "Name=Iron Maiden, AlbumCount=21，共204行",
                null,
                null,
                null);
        String resolved = FollowUpResolver.resolve("我要的是总数", List.of(breakdown));
        assertThat(resolved).isEqualTo("所有专辑的总数");
    }

    @Test
    void bareTotalWithoutHistoryStaysUnchanged() {
        String q = "我要的是总数";
        assertThat(FollowUpResolver.looksBareTotal(q)).isTrue();
        assertThat(FollowUpResolver.resolve(q, List.of())).isEqualTo(q);
        assertThat(FollowUpResolver.resolve(q, null)).isEqualTo(q);
    }

    @Test
    void bareTotalAfterArtistHeadcountUsesArtistTotal() {
        ConversationTurn artists = new ConversationTurn(
                "艺术家有多少人",
                "艺术家有多少人",
                Map.of("对象", "艺术家"),
                "cnt=275",
                null,
                null,
                null);
        String resolved = FollowUpResolver.resolve("总共有多少个", List.of(artists));
        assertThat(resolved).isEqualTo("所有艺术家的总数");
    }

    @Test
    void albumFollowUpAfterArtistCountAsksForTheAlbumTotal() {
        ConversationTurn artists = new ConversationTurn(
                "一共有多少位艺术家？",
                "一共有多少位艺术家？",
                Map.of("对象", "艺术家", "指标", "数量"),
                "COUNT(*)=275",
                null,
                null,
                null);
        assertThat(FollowUpResolver.resolve("专辑呢？", List.of(artists)))
                .isEqualTo("一共有多少张专辑？");
    }

    @Test
    void whoHasMostUsesTheLatestObjectInsteadOfCountingNames() {
        ConversationTurn albums = new ConversationTurn(
                "一共有多少张专辑？",
                "一共有多少张专辑？",
                Map.of("对象", "专辑", "指标", "数量"),
                "COUNT(*)=347",
                null,
                null,
                null);
        assertThat(FollowUpResolver.resolve("谁最多？", List.of(albums)))
                .isEqualTo("哪位艺术家的专辑数量最多？");
    }

    @Test
    void speakerItFollowUpStaysOnTheManual() {
        ConversationTurn manual = new ConversationTurn(
                "音箱手册里的产品名称是什么？",
                "音箱手册里的产品名称是什么？",
                Map.of(),
                null,
                "manual 第1页: Portable BT Speaker",
                null,
                null);
        String resolved = FollowUpResolver.resolve("它支持哪些播放方式？", List.of(manual));
        assertThat(resolved).contains("说明书").contains("播放").contains("不要查数据库");
        assertThat(resolved).doesNotContain("艺术家有多少位");
        assertThat(resolved).doesNotContain("产品名称是什么");
    }

    @Test
    void speakerFollowUpDoesNotStackThePreviousRewrite() {
        ConversationTurn manual = new ConversationTurn(
                "它支持哪些播放方式？",
                "根据已经入库的说明书回答：音箱手册。它支持哪些播放方式？。不要查数据库。",
                Map.of(),
                null,
                "manual 第1页: Portable BT Speaker",
                null,
                null);
        String resolved = FollowUpResolver.resolve("其中不用无线的有哪些？", List.of(manual));
        assertThat(resolved).contains("音箱手册").contains("不用无线").contains("不要查数据库");
        assertThat(resolved).doesNotContain("播放方式");
    }

    @Test
    void resumeManualAfterSqlSwitch() {
        ConversationTurn manual = new ConversationTurn(
                "音箱手册里的产品名称是什么？",
                "音箱手册里的产品名称是什么？",
                Map.of(),
                null,
                "manual 第1页: Portable BT Speaker",
                null,
                null);
        ConversationTurn sql = new ConversationTurn(
                "顺便算一下数据库里有多少种音乐流派。",
                "顺便算一下数据库里有多少种音乐流派。",
                Map.of("对象", "音乐类型"),
                "cnt=25",
                null,
                null,
                null);
        String resolved = FollowUpResolver.resolve("回到刚才那个手册，它充满电要多久？", List.of(manual, sql));
        assertThat(resolved).contains("说明书").contains("充满电").contains("不要查数据库");
        assertThat(resolved).contains("手册");
    }

    @Test
    void invoiceAmongThemDoesNotBecomeAManualQuestion() {
        ConversationTurn previous = new ConversationTurn(
                "他们总共下了多少张发票？",
                "这些德国客户总共下了多少张发票？",
                Map.of("对象", "发票"),
                "TotalInvoices=28",
                null,
                null,
                null);
        String resolved = FollowUpResolver.resolve("其中总额超过 10 的有几张？", List.of(previous));
        assertThat(resolved).doesNotContain("说明书");
        assertThat(resolved).contains("德国");
        assertThat(resolved).contains("超过 10");
    }

    @Test
    void anotherVersionStaysOnTheManual() {
        ConversationTurn manual = new ConversationTurn(
                "便携蓝牙音箱的蓝牙版本和无线距离是多少？",
                "便携蓝牙音箱的蓝牙版本和无线距离是多少？",
                Map.of(),
                null,
                "manual 第1页: Bluetooth version: V5.0",
                null,
                null);
        String resolved = FollowUpResolver.resolve("还有别的版本吗？", List.of(manual));
        assertThat(resolved).contains("还有没有其他版本").contains("只有这一个").doesNotContain("艺术家有多少位");
    }

    @Test
    void vancouverEllipsisKeepsCanada() {
        ConversationTurn previous = new ConversationTurn(
                "加拿大客户有多少位？",
                "加拿大客户有多少位？",
                Map.of("对象", "客户"),
                "customer_count=8",
                null,
                null,
                null);
        String resolved = FollowUpResolver.resolve("只看住在温哥华的。", List.of(previous));
        assertThat(resolved).contains("加拿大");
        assertThat(resolved).contains("温哥华");
    }

    @Test
    void vancouverAfterJaneDropsTheSupportRep() {
        ConversationTurn previous = new ConversationTurn(
                "他们里面有多少位由 Jane Peacock 支持？",
                "这些加拿大客户里面有多少位由 Jane Peacock 支持？",
                Map.of("对象", "客户"),
                "customer_count=5",
                null,
                null,
                null);
        String resolved = FollowUpResolver.resolve("只看住在温哥华的。", List.of(previous));
        assertThat(resolved).contains("加拿大");
        assertThat(resolved).contains("温哥华");
        assertThat(resolved).doesNotContain("Jane");
        assertThat(resolved).doesNotContain("支持");
    }

    @Test
    void nullSqlCellStillLeavesYearHistory() {
        java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("total_sales", null);
        Nl2SqlResponse sql = new Nl2SqlResponse(
                "q",
                "select",
                List.of(row),
                1,
                1,
                null,
                List.of(),
                List.of(),
                null,
                null);
        ConversationTurn turn = TurnSummarizer.summarize(
                "该国 2010 年的销售额呢？",
                "USA 2010 年的销售额呢？",
                Map.of("对象", "销售额"),
                responseWith(sql));
        assertThat(turn.sqlSummary()).isEqualTo("无结果");
        String resolved = FollowUpResolver.resolve("年份改成 2011。", List.of(turn));
        assertThat(resolved).contains("USA");
        assertThat(resolved).contains("2011");
        assertThat(resolved).doesNotContain("2010");
        assertThat(resolved).doesNotContain("改成");
        assertThat(resolved).doesNotContain("哪个国家");
    }

    @Test
    void yearChangeRewritesPreviousSqlYear() {
        ConversationTurn previous = new ConversationTurn(
                "该国 2010 年的销售额呢？",
                "USA 2010 年的销售额呢？",
                Map.of("对象", "销售额", "时间", "2010"),
                "Total=null",
                null,
                null,
                null);
        String resolved = FollowUpResolver.resolve("年份改成 2011。", List.of(previous));
        assertThat(resolved).contains("2011");
        assertThat(resolved).contains("USA");
        assertThat(resolved).doesNotContain("2010");
        assertThat(resolved).doesNotContain("改成");
    }

    @Test
    void dropJaneKeepsCanadaList() {
        ConversationTurn previous = new ConversationTurn(
                "更正：我不是要城市条件，是要账单国家为加拿大且 Jane 支持的客户名单。",
                "账单国家为加拿大且 Jane 支持的客户名单",
                Map.of("对象", "客户"),
                "FirstName=...,共5行",
                null,
                null,
                null);
        String resolved = FollowUpResolver.resolve("再去掉 Jane 条件，按姓氏排序。", List.of(previous));
        assertThat(resolved).contains("账单国家");
        assertThat(resolved).contains("加拿大");
        assertThat(resolved).contains("名单");
        assertThat(resolved).contains("姓氏");
        assertThat(resolved).doesNotContain("Jane");
        assertThat(resolved).doesNotContain("去掉");
    }

    @Test
    void wrongCountryCorrectionReplacesThePreviousCountry() {
        ConversationTurn previous = new ConversationTurn(
                "芬兰的发票总额是多少？",
                "芬兰的发票总额是多少？",
                Map.of("对象", "发票"),
                "Total=41.62",
                null,
                null,
                null);
        String resolved = FollowUpResolver.resolve("说错了，是奥地利。", List.of(previous));
        assertThat(resolved).contains("奥地利");
        assertThat(resolved).contains("发票总额");
        assertThat(resolved).doesNotContain("芬兰");
    }

    @Test
    void addingFranceSwitchesToASalesComparison() {
        ConversationTurn previous = new ConversationTurn(
                "其中总额超过 10 的有几张？",
                "这些德国客户中总额超过 10 的发票有几张？",
                Map.of("对象", "发票"),
                "cnt=7",
                null,
                null,
                null);
        String resolved = FollowUpResolver.resolve("再加上法国，一起比较两国总销售额。", List.of(previous));
        assertThat(resolved).contains("德国");
        assertThat(resolved).contains("法国");
        assertThat(resolved).contains("销售额");
        assertThat(resolved).contains("按账单国家名称排序");
        assertThat(resolved).doesNotContain("超过");
        assertThat(resolved).doesNotContain("有几张");
    }

    @Test
    void explicitCountrySwitchKeepsGermanyNotUsa() {
        ConversationTurn previous = new ConversationTurn(
                "账单销售总额最高的是哪个国家？",
                "账单销售总额最高的是哪个国家？",
                Map.of("对象", "发票"),
                "BillingCountry=USA, Total=523.06",
                null,
                null,
                null);
        String resolved = FollowUpResolver.resolve("刚才的国家不要沿用，改查德国的总销售额。", List.of(previous));
        assertThat(resolved).contains("德国");
        assertThat(resolved).doesNotContain("USA");
        assertThat(resolved).doesNotContain("该国");
    }

    @Test
    void topCustomersKeepBoundCountry() {
        ConversationTurn previous = new ConversationTurn(
                "该国 2010 年的销售额呢？",
                "USA 2010 年的销售额呢？",
                Map.of("对象", "销售额"),
                "Total=null",
                null,
                null,
                null);
        String resolved = FollowUpResolver.resolve("不要年份限制，按客户列出该国消费前三名。", List.of(previous));
        assertThat(resolved).contains("USA");
        assertThat(resolved).contains("前三");
        assertThat(resolved).doesNotContain("该国");
        assertThat(resolved).contains("不要年份");
        assertThat(resolved).contains("发票总额");
        assertThat(resolved).doesNotContain("消费前");
    }

    @Test
    void iMeanGermanyLooksLikeSlotFill() {
        assertThat(FollowUpResolver.looksLikeSlotFill("我指德国。")).isTrue();
        assertThat(FollowUpResolver.looksLikeSlotFill("德国")).isTrue();
        assertThat(FollowUpResolver.looksLikeSlotFill("刚才的国家不要沿用，改查德国的总销售额。")).isFalse();
        assertThat(FollowUpResolver.looksLikeSlotFill("加拿大客户有多少位？")).isFalse();
    }

    @Test
    void theyInheritsCanadaCustomersNotAFreshGuess() {
        ConversationTurn previous = new ConversationTurn(
                "加拿大客户有多少位？",
                "加拿大客户有多少位？",
                Map.of("对象", "客户"),
                "customer_count=8",
                null,
                null,
                null);
        String resolved = FollowUpResolver.resolve("他们里面有多少位由 Jane Peacock 支持？", List.of(previous));
        assertThat(resolved).contains("加拿大");
        assertThat(resolved).contains("客户");
        assertThat(resolved).contains("Jane Peacock");
        assertThat(resolved).doesNotContain("他们");
        assertThat(resolved).doesNotContain("USA");
    }

    @Test
    void theyInheritsGermanyCustomersForInvoiceCount() {
        ConversationTurn previous = new ConversationTurn(
                "我指德国",
                "德国客户有多少位？",
                Map.of("对象", "客户", "过滤条件", "已给出"),
                "customer_count=4",
                null,
                null,
                null);
        String resolved = FollowUpResolver.resolve("他们总共下了多少张发票？", List.of(previous));
        assertThat(resolved).contains("德国");
        assertThat(resolved).contains("客户");
        assertThat(resolved).contains("发票");
        assertThat(resolved).doesNotContain("他们");
    }

    @Test
    void danglingCountryWithoutHistoryStaysUnbound() {
        String listed = "把那个国家的客户列出来。";
        assertThat(FollowUpResolver.resolve(listed, List.of())).isEqualTo(listed);
        String prior = "上一场对话里的那个国家有多少客户？";
        assertThat(FollowUpResolver.resolve(prior, List.of())).isEqualTo(prior);
        assertThat(FollowUpResolver.resolve(prior, null)).isEqualTo(prior);
    }

    @Test
    void sameSessionCountryBindsThatCountry() {
        ConversationTurn previous = new ConversationTurn(
                "加拿大客户有多少位？",
                "加拿大客户有多少位？",
                Map.of("对象", "客户"),
                "customer_count=8",
                null,
                null,
                null);
        String resolved = FollowUpResolver.resolve("把那个国家的客户列出来。", List.of(previous));
        assertThat(resolved).contains("加拿大");
        assertThat(resolved).doesNotContain("那个国家");
        assertThat(resolved).doesNotContain("USA");
    }

    @Test
    void priorSessionPhraseDoesNotBindCurrentCountry() {
        ConversationTurn previous = new ConversationTurn(
                "加拿大客户有多少位？",
                "加拿大客户有多少位？",
                Map.of("对象", "客户"),
                "customer_count=8",
                null,
                null,
                null);
        String resolved = FollowUpResolver.resolve("上一场对话里的那个国家有多少客户？", List.of(previous));
        assertThat(resolved).contains("那个国家");
        assertThat(resolved).contains("上一场对话");
        assertThat(resolved).doesNotContain("加拿大");
        assertThat(resolved).doesNotContain("USA");
    }

    @Test
    void thatCountryIsNotReplacedByAPersonName() {
        String resolved = FollowUpResolver.resolve("把那个国家的客户列出来。", List.of(personTurn("Astrid Gruber")));
        assertThat(resolved).contains("那个国家");
        assertThat(resolved).doesNotContain("Astrid");
    }

    @Test
    void sqlCountryResultBindsThisCountry() {
        ConversationTurn previous = new ConversationTurn(
                "账单销售总额最高的是哪个国家？",
                "账单销售总额最高的是哪个国家？",
                Map.of("对象", "发票"),
                "BillingCountry=USA, Total=523.06",
                null,
                null,
                null);
        String resolved = FollowUpResolver.resolve("该国 2010 年的销售额呢？", List.of(previous));
        assertThat(resolved).contains("USA");
        assertThat(resolved).doesNotContain("该国");
    }

    private static ConversationTurn personTurn(String name) {
        return new ConversationTurn(
                "谁",
                "谁",
                Map.of("对象", "客户"),
                "FirstName=Astrid, LastName=Gruber",
                null,
                name,
                "person");
    }

    @Test
    void namedSubjectKeepsItsOwnPronoun() {
        List<ConversationTurn> history = List.of(personTurn("AC/DC"));
        assertThat(FollowUpResolver.resolve("Aisha Duo这个人是谁", history))
                .isEqualTo("Aisha Duo这个人是谁");
        assertThat(FollowUpResolver.resolve("Aisha Duo那个人是谁", history))
                .isEqualTo("Aisha Duo那个人是谁");
        assertThat(FollowUpResolver.resolve("Aisha Duo他是谁", history))
                .isEqualTo("Aisha Duo他是谁");
    }

    @Test
    void customerAppositiveBindsThePreviousCustomer() {
        List<ConversationTurn> history = List.of(personTurn("Helena Holý"));
        assertThat(FollowUpResolver.resolve("这个客户来自哪个国家？", history))
                .isEqualTo("Helena Holý来自哪个国家？");
        assertThat(FollowUpResolver.resolve("那个客户有多少张发票？", history))
                .isEqualTo("Helena Holý有多少张发票？");
    }

    @Test
    void ordinalFollowUpPicksTheMatchingRowOfThePriorResultSet() {
        List<ConversationTurn> history = List.of(new ConversationTurn(
                "专辑数量最多的10位艺术家是谁？",
                "专辑数量最多的10位艺术家是谁？",
                Map.of("对象", "艺术家"),
                "Artist=Iron Maiden, AlbumCount=21",
                null,
                "Iron Maiden",
                "person",
                List.of("Iron Maiden", "Led Zeppelin", "Deep Purple")));

        assertThat(FollowUpResolver.resolve("第一位有多少张专辑？", history))
                .isEqualTo("Iron Maiden有多少张专辑？");
        assertThat(FollowUpResolver.resolve("第二位呢？", history))
                .isEqualTo("Led Zeppelin的专辑数量是多少？");
        assertThat(FollowUpResolver.resolve("第三位呢？", history))
                .isEqualTo("Deep Purple的专辑数量是多少？");
    }

    @Test
    void leadingPronounStillBindsTheEarlierSaleSubject() {
        List<ConversationTurn> history = List.of(personTurn("AC/DC"));
        assertThat(FollowUpResolver.resolve("这个人一共有多少张发票？", history))
                .isEqualTo("AC/DC一共有多少张发票？");
        String withLeadIn = FollowUpResolver.resolve("刚才那个人有多少张发票？", history);
        assertThat(withLeadIn).contains("AC/DC");
        assertThat(withLeadIn).doesNotContain("那个人");
    }

    @Test
    void newQuestionDoesNotInheritSessionFacts() {
        List<ConversationTurn> history = List.of(
                new ConversationTurn(
                        "首字母带A的艺术家有哪些？",
                        "首字母带A的艺术家有哪些？",
                        Map.of(),
                        "Name=AC/DC，共26行",
                        null,
                        "AC/DC",
                        "person",
                        List.of("AC/DC", "Accept"),
                        null,
                        "AC/DC、Accept 等 26 位"));
        assertThat(FollowUpResolver.context(history, "Aisha Duo这个人是谁")).isNull();
        assertThat(FollowUpResolver.context(history, "那个人一共有多少张发票？"))
                .contains("AC/DC");
        assertThat(FollowUpResolver.context(history)).isNotNull();
    }

    private static AskResponse responseWith(Nl2SqlResponse sql) {
        return new AskResponse("q", null, null, 1, "ok", sql, List.of(), List.of(), null, null, null);
    }
}

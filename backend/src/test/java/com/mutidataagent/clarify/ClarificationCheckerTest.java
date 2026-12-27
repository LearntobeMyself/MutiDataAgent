package com.mutidataagent.clarify;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ClarificationCheckerTest {

    private final ClarificationChecker checker = new ClarificationChecker();

    @Test
    void growthWithoutTimeAsksForTime() {
        SlotCheck check = checker.check("发票总额的同比是多少？");
        assertThat(check.needsClarification()).isTrue();
        assertThat(check.missing()).contains("时间");
        assertThat(check.slots()).containsEntry("对象", "发票");
    }

    @Test
    void growthWithoutObjectAsksForObjectAndTime() {
        SlotCheck check = checker.check("增长率是多少？");
        assertThat(check.missing()).contains("时间", "对象");
        assertThat(check.clarificationQuestion()).contains("时间");
        assertThat(check.clarificationQuestion()).contains("对象");
        assertThat(check.clarificationQuestion()).contains("增长率");
        assertThat(check.clarificationQuestion()).doesNotContain("请补充对象。");
    }

    @Test
    void completeCountDoesNotAsk() {
        SlotCheck check = checker.check("一共有多少位艺术家？");
        assertThat(check.needsClarification()).isFalse();
        assertThat(checker.check("发票有几张").needsClarification()).isFalse();
        assertThat(checker.check("员工一共几位").needsClarification()).isFalse();
        assertThat(checker.check("公司有幾位員工？").needsClarification()).isFalse();
        assertThat(checker.check("专辑有几个").needsClarification()).isFalse();
        assertThat(checker.check("统计更新后的记录数").needsClarification()).isFalse();
        assertThat(checker.check("查询删除标记").needsClarification()).isFalse();
        assertThat(checker.check("一共几首歌？").needsClarification()).isFalse();
    }

    @Test
    void completeInvoiceTotalDoesNotAsk() {
        SlotCheck check = checker.check("客户 Astrid Gruber 的发票总额是多少？");
        assertThat(check.needsClarification()).isFalse();
    }

    @Test
    void documentQuestionDoesNotAsk() {
        SlotCheck check = checker.check("What Bluetooth version does this portable speaker use?");
        assertThat(check.needsClarification()).isFalse();
        assertThat(checker.check("打开包装后先核对什么？").needsClarification()).isFalse();
        assertThat(checker.check("请根据文档引用他演奏特点的原句，并说明在哪一页。").needsClarification()).isFalse();
        assertThat(checker.check("这台便携音箱的保修期是多久？").needsClarification()).isFalse();
        assertThat(checker.check("《论语·学而》里，孔子说学过的东西按时复习，是怎样的心情？").needsClarification())
                .isFalse();
        assertThat(checker.check("根据已入库的《论语》，有朋自远方来，是怎样的心情？").needsClarification())
                .isFalse();
        assertThat(checker.check("According to the ingested Constitution, how many senators does Article 8 create?")
                .needsClarification()).isFalse();
    }

    @Test
    void operationCountExplainsTheMissingAuditSource() {
        SlotCheck check = checker.check("统计删除操作的次数");
        assertThat(check.needsClarification()).isTrue();
        assertThat(check.missing()).containsExactly("审计数据源");
        assertThat(check.clarificationQuestion()).contains("不能从现有行数反推出删除次数");
    }

    @Test
    void crossSourceChecksOnlySqlSubQuestion() {
        // 跨源问题只检查 SQL 子问题：这里 SQL 部分缺时间，应触发澄清；文档子问题不阻塞。
        SlotCheck check = checker.check("发票增长率是多少？再看手册里的蓝牙版本。");
        assertThat(check.needsClarification()).isTrue();
        assertThat(check.missing()).contains("时间");
        assertThat(check.slots()).containsEntry("对象", "发票");
    }

    @Test
    void crossSourceWithCompleteSqlSubQuestionDoesNotAsk() {
        SlotCheck check = checker.check("2024年销售额增长率是多少？再看文档里的蓝牙版本。");
        assertThat(check.needsClarification()).isFalse();
    }

    @Test
    void supplementFillsTheMissingTime() {
        String merged = ClarificationChecker.merge("发票总额的同比是多少？", "2013年对比2012年");
        assertThat(checker.check(merged).needsClarification()).isFalse();
    }

    @Test
    void objectWithoutAMetricAsksForTheMetric() {
        SlotCheck check = checker.check("帮我查一下艺术家");
        assertThat(check.missing()).contains("指标");
    }

    @Test
    void personCountWithoutARoleAsksForTheObject() {
        SlotCheck check = checker.check("有多少人？");
        assertThat(check.missing()).contains("对象");
        assertThat(check.clarificationQuestion()).contains("客户");
    }

    @Test
    void historicalPopulationIsNotADatabasePersonCount() {
        SlotCheck check = checker.check("1790年加利福尼亚有多少人？");
        assertThat(check.needsClarification()).isFalse();
    }

    @Test
    void cityPersonCountIsNotACensusQuestion() {
        SlotCheck check = checker.check("广州有多少人？");
        assertThat(check.needsClarification()).isTrue();
        assertThat(check.missing()).contains("对象");
    }

    /** 「他有多少张专辑」有对象（专辑），但没有任何可绑定的人，仍然要问清是谁。 */
    @Test
    void danglingPronounWithAConcreteObjectStillAsksWho() {
        SlotCheck check = checker.check("他有多少张专辑？");
        assertThat(check.needsClarification()).isTrue();
        assertThat(check.missing()).contains("对象");
    }

    @Test
    void translatingThePreviousSentenceIsNotASqlSlot() {
        SlotCheck check = checker.check("把上一句翻译成中文");
        assertThat(check.needsClarification()).isFalse();
    }

    @Test
    void growthRateStillAsksForTimeAndObject() {
        SlotCheck check = checker.check("增长率是多少？");
        assertThat(check.missing()).contains("时间", "对象");
    }

    @Test
    void namedCustomerClearsAFilterRequest() {
        SlotCheck open = checker.check("筛选发票");
        assertThat(open.missing()).contains("过滤条件");
        assertThat(open.clarificationQuestion()).contains("过滤条件");
        assertThat(open.clarificationQuestion()).contains("国家为 Canada");

        String merged = ClarificationChecker.merge("筛选发票", "客户 Astrid Gruber 的发票总额是多少");
        SlotCheck filled = checker.check(merged);
        assertThat(filled.needsClarification()).isFalse();
        assertThat(filled.missing()).doesNotContain("过滤条件");

        String stillOpen = ClarificationChecker.merge("筛选歌曲", "对象是歌曲");
        assertThat(checker.check(stillOpen).missing()).contains("过滤条件");
        assertThat(checker.check("客户的金额是多少？").missing()).contains("口径");
    }

    @Test
    void amountWithoutADefinitionAsksForTheCaliber() {
        SlotCheck check = checker.check("发票的金额是多少？");
        assertThat(check.missing()).contains("口径");
        assertThat(checker.check("客户 Astrid Gruber 的发票总额是多少？").needsClarification()).isFalse();
        assertThat(checker.check("歌曲金额是多少？").missing()).contains("口径");
        assertThat(checker.check("客户的金额是多少？").missing()).contains("口径");
        assertThat(checker.check("金额最高的是谁？").missing()).contains("口径");
    }

    @Test
    void determinedAmountDoesNotAskForCaliber() {
        assertThat(checker.check("平均每张发票的金额是多少？").needsClarification()).isFalse();
        assertThat(checker.check("发票金额的平均值是多少？").needsClarification()).isFalse();
        assertThat(checker.check("发票总金额是多少？").needsClarification()).isFalse();
        assertThat(checker.check("每位客户的平均消费金额是多少？").needsClarification()).isFalse();
        assertThat(checker.check("每首歌曲的平均单价是多少？").needsClarification()).isFalse();
        assertThat(checker.check("平均每張發票的金額是多少？").needsClarification()).isFalse();
        assertThat(checker.check("每张发票的 average amount 是多少？").needsClarification()).isFalse();
        assertThat(checker.check("客户 Astrid Gruber 在 2013 年的消费金额是多少？").needsClarification()).isFalse();
        assertThat(checker.check("发票编号为 88 的发票金额是多少？").needsClarification()).isFalse();
        assertThat(checker.check("国家是 Canada、2024 年开出且发票金额不低于 1 的发票有多少张？").needsClarification()).isFalse();
        assertThat(checker.check("发票金额不低于 1 是多少？").missing()).contains("口径");
    }

    @Test
    void adventureWorksPersonIsAConcreteObject() {
        assertThat(checker.check("人员一共有多少位？", "adventureworks").needsClarification()).isFalse();
        assertThat(checker.check("有电子邮箱的人员有多少位？", "adventureworks").needsClarification()).isFalse();
        assertThat(checker.check("人员一共有多少位？").missing()).contains("对象");
    }

    @Test
    void unrelatedSupplementStillAsksForTheObject() {
        String merged = ClarificationChecker.merge("哪个最高？", "今天天气很好");
        SlotCheck check = checker.check(merged);
        assertThat(check.missing()).contains("对象");
        assertThat(checker.check(ClarificationChecker.merge("哪个最高？", "嗯")).missing()).contains("对象");
    }

    @Test
    void vagueQuestionAsksForTheObject() {
        SlotCheck check = checker.check("这个怎么样");
        assertThat(check.needsClarification()).isTrue();
        assertThat(check.missing()).contains("对象");
        assertThat(checker.check("帮我查一下").missing()).contains("对象");
        assertThat(checker.check("总结一下").missing()).contains("对象");
        assertThat(checker.check("看看").missing()).contains("对象");
        assertThat(checker.check("员工的上级是谁").needsClarification()).isFalse();
        assertThat(checker.check("员工的上级").needsClarification()).isFalse();
    }

    @Test
    void moistureQuestionExplainsObjectInPlainWords() {
        SlotCheck check = checker.check("梅雨季节防潮要放入什么？");
        assertThat(check.needsClarification()).isTrue();
        assertThat(check.missing()).contains("对象");
        assertThat(check.clarificationQuestion()).contains("对象");
        assertThat(check.clarificationQuestion()).contains("防潮");
        assertThat(check.clarificationQuestion()).contains("衣柜");
        assertThat(check.clarificationQuestion()).doesNotContain("请补充对象。");
    }

    @Test
    void moistureWithObjectDoesNotAskAgain() {
        // Any user-named target proceeds - not a closed whitelist.
        assertThat(checker.check("鞋子怎么防潮").needsClarification()).isFalse();
        assertThat(checker.check("鞋子怎么防潮").missing()).doesNotContain("对象");
        assertThat(checker.check("衣柜防潮放什么").needsClarification()).isFalse();
        assertThat(checker.check("箱子里要放干燥剂吗").needsClarification()).isFalse();
        assertThat(checker.check("鞋柜防潮放什么").needsClarification()).isFalse();
        assertThat(checker.check("书柜里要放干燥剂吗").needsClarification()).isFalse();
        assertThat(checker.check("露营帐篷怎么防潮").needsClarification()).isFalse();
        assertThat(checker.check("相机包防潮放什么").needsClarification()).isFalse();
    }

    @Test
    void moistureSupplementWithObjectClearsMissingObject() {
        String merged = ClarificationChecker.merge("梅雨季节防潮要放入什么？", "鞋子怎么防潮");
        SlotCheck check = checker.check(merged);
        assertThat(check.needsClarification()).isFalse();
        assertThat(check.missing()).doesNotContain("对象");

        String invented = ClarificationChecker.merge("梅雨季节防潮要放入什么？", "书柜里要放干燥剂吗");
        assertThat(checker.check(invented).needsClarification()).isFalse();
        assertThat(checker.check(invented).missing()).doesNotContain("对象");
    }

    @Test
    void refusalIsRecognizedOnlyAsASupplement() {
        assertThat(checker.refuses("不补充")).isTrue();
        assertThat(checker.refuses("我拒绝补充")).isTrue();
        assertThat(checker.refuses("一共有多少位艺术家？")).isFalse();
    }

    @Test
    void growthWithEntityAndTimeAsksForMeasureCaliber() {
        SlotCheck check = checker.check("2024年艺术家的增长率是多少？");
        assertThat(check.needsClarification()).isTrue();
        assertThat(check.missing()).contains("口径");
        assertThat(check.clarificationQuestion()).contains("销售额");
    }

    @Test
    void growthWithSalesMeasureDoesNotAskCaliber() {
        SlotCheck check = checker.check("2024年销售额增长率是多少？");
        assertThat(check.missing()).doesNotContain("口径");
        assertThat(check.needsClarification()).isFalse();
    }


    @Test
    void refusalMessageNamesMissingSlotsAndStopReason() {
        String q = ClarificationChecker.merge(
                ClarificationChecker.merge("增长率是多少？", "2024"),
                "艺术家");
        SlotCheck check = checker.check(q);
        String refusal = checker.refusalMessage(check);
        assertThat(refusal).contains("拒绝补充");
        assertThat(refusal).contains("口径");
        assertThat(refusal).contains("停止");
        assertThat(refusal).contains("不再查询");
        assertThat(refusal).doesNotContain("销售额");
    }

    @Test
    void refusalMessageWithoutMissingSlotsStillStops() {
        String refusal = checker.refusalMessage(new SlotCheck(Map.of(), List.of(), null));
        assertThat(refusal).contains("拒绝补充");
        assertThat(refusal).contains("停止");
    }

    @Test
    void finalRemindQuestion_stillNamesMissingAndExamples() {
        String q = ClarificationChecker.merge(
                ClarificationChecker.merge("增长率是多少？", "2024"),
                "艺术家");
        SlotCheck check = checker.check(q);
        String remind = checker.finalRemindQuestion(check);
        assertThat(remind).containsAnyOf("口径", "销售额");
        assertThat(remind).containsAnyOf("还差关键信息", "你可以这样补充");
        assertThat(remind).contains("不再查询");
        assertThat(remind).doesNotContain("停止");
        assertThat(remind).isNotEqualTo("连续两轮仍缺信息，不再查询。");
    }

    @Test
    void customerListDoesNotAskForAMetric() {
        SlotCheck check = checker.check("更正：我不是要城市条件，是要账单国家为加拿大且 Jane 支持的客户名单。");
        assertThat(check.needsClarification()).isFalse();
        assertThat(check.missing()).doesNotContain("指标");
    }

    @Test
    void germanyTotalSalesDoesNotAskMetric() {
        SlotCheck check = checker.check("刚才的国家不要沿用，改查德国的总销售额。");
        assertThat(check.needsClarification()).isFalse();
        assertThat(check.missing()).doesNotContain("指标");
    }

    @Test
    void franceBillAverageIsComplete() {
        SlotCheck check = checker.check("法国账单的平均金额是多少？保留两位小数。");
        assertThat(check.needsClarification()).isFalse();
        assertThat(check.missing()).doesNotContain("口径");
    }

    @Test
    void rockStatsWithoutAMetricAsksForTheMetric() {
        SlotCheck check = checker.check("统计一下摇滚。");
        assertThat(check.needsClarification()).isTrue();
        assertThat(check.missing()).contains("指标");
        assertThat(check.clarificationQuestion()).containsAnyOf("指标", "数量", "金额");
    }

    @Test
    void theseCustomersWithoutASetAsksWhich() {
        SlotCheck check = checker.check("这些客户的总额是多少？");
        assertThat(check.needsClarification()).isTrue();
        assertThat(check.missing()).contains("过滤条件");
        assertThat(check.clarificationQuestion()).contains("国家");
    }

    @Test
    void danglingSheAsksWho() {
        SlotCheck check = checker.check("她买了多少？");
        assertThat(check.needsClarification()).isTrue();
        assertThat(check.missing()).contains("对象");
        assertThat(check.clarificationQuestion()).contains("对象");
    }

    @Test
    void unboundTheyWithBillTotalStillAsksWho() {
        SlotCheck check = checker.check("他们的账单总额是多少？");
        assertThat(check.needsClarification()).isTrue();
        assertThat(check.missing()).contains("对象");
    }

    @Test
    void demonstrativePersonStillAsksWho() {
        SlotCheck check = checker.check("这个人买了多少？");
        assertThat(check.needsClarification()).isTrue();
        assertThat(check.missing()).contains("对象");
    }

    @Test
    void namedSubjectBeforeTheDemonstrativeIsNotMissingAnObject() {
        assertThat(checker.check("Aisha Duo这个人是谁").needsClarification()).isFalse();
        assertThat(checker.check("Aisha Duo那个人是谁").needsClarification()).isFalse();
        assertThat(checker.check("Aisha Duo他是谁").needsClarification()).isFalse();
    }

    @Test
    void bareAverageAsksForObject() {
        SlotCheck check = checker.check("给我平均值。");
        assertThat(check.needsClarification()).isTrue();
        assertThat(check.missing()).contains("对象");
        assertThat(check.clarificationQuestion()).contains("对象");
    }

    @Test
    void danglingCountryWithoutANameAsksWhichCountry() {
        SlotCheck listed = checker.check("把那个国家的客户列出来。");
        assertThat(listed.needsClarification()).isTrue();
        assertThat(listed.missing()).contains("过滤条件");
        assertThat(listed.clarificationQuestion()).contains("国家");
        assertThat(listed.clarificationQuestion()).doesNotContain("USA");

        SlotCheck priorSession = checker.check("上一场对话里的那个国家有多少客户？");
        assertThat(priorSession.needsClarification()).isTrue();
        assertThat(priorSession.missing()).contains("过滤条件");
        assertThat(priorSession.clarificationQuestion()).contains("国家");
    }

    @Test
    void namedCountryDoesNotAskAgain() {
        assertThat(checker.check("加拿大客户有多少位？").needsClarification()).isFalse();
        assertThat(checker.check("把德国的客户列出来。").needsClarification()).isFalse();
        assertThat(checker.check("USA 有多少位客户？").needsClarification()).isFalse();
    }

}

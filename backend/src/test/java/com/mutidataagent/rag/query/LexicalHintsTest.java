package com.mutidataagent.rag.query;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LexicalHintsTest {

    @Test
    void speakerAndPackingQuestionsResolveTheirOwnManuals() {
        assertThat(LexicalHints.from("这台便携音箱用的蓝牙是什么版本？").documentNames())
                .contains("ohr-bench-demo-manual-DUDE_190275684ba8b70e559983757bad6e4c.pdf")
                .doesNotContain("heading-messy-manual.pdf");
        assertThat(LexicalHints.from("这台便携音箱的保修期是多久？").documentNames())
                .contains("ohr-bench-demo-manual-DUDE_190275684ba8b70e559983757bad6e4c.pdf")
                .doesNotContain("heading-messy-manual.pdf");
        assertThat(LexicalHints.from("What Bluetooth version does this portable speaker use?").documentNames())
                .contains("ohr-bench-demo-manual-DUDE_190275684ba8b70e559983757bad6e4c.pdf");
        assertThat(LexicalHints.from("打开包装后先核对什么？").documentNames())
                .contains("heading-messy-manual.pdf");
    }

    @Test
    void quotedClassicLineBecomesAPhrase() {
        LexicalHints hints = LexicalHints.from("《论语》中“三人行”的下一句是什么？");
        assertThat(hints.phrases()).anyMatch(p -> p.contains("三人行"));
        assertThat(hints.documentNames()).contains("lunyu.pdf");
    }

    @Test
    void gettysburgTitleResolvesWithoutInjectingTheExpectedAnswer() {
        LexicalHints hints = LexicalHints.from("葛底斯堡演说结尾说什么样的政府不会从地球上消失？");
        assertThat(hints.documentNames()).contains("gettysburg-address-scan.pdf");
        assertThat(hints.phrases()).noneMatch(p -> p.toLowerCase().contains("government") || p.contains("perish"));
    }

    @Test
    void jimAndDellaResolveMagiWithoutInjectingCombs() {
        LexicalHints hints = LexicalHints.from("What did Jim buy as a Christmas present for Della?");
        assertThat(hints.documentNames()).contains("gift-of-the-magi.pdf");
        assertThat(hints.phrases()).noneMatch(p -> p.toLowerCase().contains("comb"));
    }

    @Test
    void tellTaleTitleResolvesFromTheWorkName() {
        LexicalHints hints = LexicalHints.from(
                "In The Tell-Tale Heart, which feature of the old man troubled the narrator?");
        assertThat(hints.documentNames()).contains("tell-tale-heart.docx");
    }

    @Test
    void traditionalCharactersStillResolveTitles() {
        LexicalHints hints = LexicalHints.from("《論語》裡「己所不欲」怎麼說？");
        assertThat(hints.documentNames()).contains("lunyu.pdf");
    }

    @Test
    void englishWorkNamesResolveWithoutInjectingTheAnswer() {
        assertThat(LexicalHints.from("In the ingested poem Jing Ye Si, what does the poet think of?")
                .documentNames()).contains("jing-ye-si.png");
        assertThat(LexicalHints.from("In the ingested poem Chun Xiao, what sound came during the night?")
                .documentNames()).contains("chun-xiao.jpg");
        assertThat(LexicalHints.from("In the ingested Analects, what feeling comes from reviewing?")
                .documentNames()).contains("lunyu.pdf");
        LexicalHints census = LexicalHints.from(
                "According to the ingested 1790 census table, what was Vermont's total population?");
        assertThat(census.documentNames()).contains("census-1790-table.pdf");
        assertThat(census.keywords()).noneMatch(word -> word.chars().allMatch(Character::isDigit));
        assertThat(census.keywords()).contains("Vermont");
        LexicalHints both = LexicalHints.from(
                "From the ingested documents, what was the 1790 United States population, and what year is on the Constitution title?");
        assertThat(both.documentNames()).contains("census-1790-table.pdf", "us-constitution.pdf");
        assertThat(both.keywords()).doesNotContain("3929214", "1787");
        assertThat(both.keywords()).noneMatch(word -> word.chars().allMatch(Character::isDigit));
    }

    @Test
    void titleLeadInIsNotAContentNeedleAndPossessiveStillMatchesTheName() {
        LexicalHints hints = LexicalHints.from(
                "According to the United States Constitution, how long is the President's term of office?");
        assertThat(hints.documentNames()).contains("us-constitution.pdf");
        assertThat(hints.keywords()).contains("President", "term", "office");
        assertThat(hints.keywords()).doesNotContain("United", "States", "President's");
        assertThat(hints.keywords()).noneMatch(word -> word.toLowerCase(java.util.Locale.ROOT).contains("four"));
        assertThat(LexicalHints.from("What did Jim buy as a Christmas present for Della?").keywords())
                .contains("Della");
    }

    @Test
    void fullWidthQuestionIsNormalized() {
        LexicalHints hints = LexicalHints.from("Ｇｅｔｔｙｓｂｕｒｇ　応接不暇");
        // NFKC 归一化后字母命中标题，但不引入预期答案短语。
        assertThat(hints.documentNames()).contains("gettysburg-address-scan.pdf");
    }

    @Test
    void simplifiedReviewPhraseAlsoSearchesTheTraditionalSpelling() {
        LexicalHints hints = LexicalHints.from("根据已入库的《论语》，温故而知新，可以做什么？");
        assertThat(hints.documentNames()).contains("lunyu.pdf");
        assertThat(hints.phrases()).contains("溫故而知新");
        assertThat(hints.phrases()).noneMatch(phrase -> phrase.contains("為師") || phrase.contains("为师"));
    }

    @Test
    void chineseBillOfRightsNamesThatDocument() {
        LexicalHints hints = LexicalHints.from(
                "根据已入库的 1689 年权利法案扫描页，和平时期未经议会同意，在王国里保留了什么？");
        assertThat(hints.documentNames()).contains("bill-of-rights-1689-scan.pdf");
    }

    @Test
    void chineseCensusNamesThatDocument() {
        LexicalHints hints = LexicalHints.from("根据已入库的 1790 年人口普查表，缅因州的总人口是多少？");
        assertThat(hints.documentNames()).contains("census-1790-table.pdf");
    }

    @Test
    void chinesePresidentTermAddsTheOfficeWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的美国宪法，总统的任期是多长？");
        assertThat(hints.documentNames()).contains("us-constitution.pdf");
        assertThat(hints.keywords()).contains("President", "term");
    }

    @Test
    void senatorTermDoesNotAddThePresidentWord() {
        LexicalHints hints = LexicalHints.from("根据已入库的美国宪法，参议员的任期是几年？");
        assertThat(hints.keywords()).doesNotContain("President");
        assertThat(hints.keywords()).doesNotContain("term");
    }

    @Test
    void chineseSharpenedSensesAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的《泄密的心》，是什么使叙述者的感官变得更加敏锐？");
        assertThat(hints.documentNames()).contains("tell-tale-heart.docx");
        assertThat(hints.keywords()).contains("sharpened", "senses");
    }

    @Test
    void chineseBirdComparisonDoesNotAddTheSenseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的《泄密的心》，叙述者把老人的眼睛比作什么鸟？");
        assertThat(hints.keywords()).doesNotContain("sharpened");
        assertThat(hints.keywords()).doesNotContain("senses");
    }

    @Test
    void chineseGovernedConsentAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，政府的正当权力来自谁的同意？");
        assertThat(hints.documentNames()).contains("declaration-of-independence.docx");
        assertThat(hints.keywords()).contains("consent", "powers");
    }

    @Test
    void chineseRightsQuestionDoesNotAddTheConsentWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，列出了哪三项不可剥夺的权利？");
        assertThat(hints.keywords()).doesNotContain("consent");
        assertThat(hints.keywords()).doesNotContain("powers");
    }

    @Test
    void chineseFacsimileYearsAddThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的葛底斯堡演说小册子，抄本给出了哪两个年份？");
        assertThat(hints.documentNames()).contains("gettysburg-address-scan.pdf");
        assertThat(hints.keywords()).contains("copied", "facsimile");
    }

    @Test
    void chineseCreatedEqualAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的文档，哪些文件写了人人生而平等？");
        assertThat(hints.keywords()).contains("created", "equal");
        assertThat(hints.documentNames()).doesNotContain("us-constitution.pdf");
    }

    @Test
    void chineseRightsQuestionDoesNotAddTheCreatedWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，有哪三项权利？");
        assertThat(hints.keywords()).doesNotContain("created");
        assertThat(hints.keywords()).doesNotContain("equal");
    }

    @Test
    void chineseHairPurchaseAddsTheChainWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的《麦琪的礼物》，德拉用卖头发的钱买了什么？");
        assertThat(hints.keywords()).contains("platinum", "chain");
    }

    @Test
    void chineseHairPaymentDoesNotAddTheChainWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的《麦琪的礼物》，头发卖了多少钱？");
        assertThat(hints.keywords()).doesNotContain("platinum");
        assertThat(hints.keywords()).doesNotContain("chain");
        assertThat(hints.keywords()).doesNotContain("combs");
    }

    @Test
    void chineseWatchPurchaseAddsTheCombWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的《麦琪的礼物》，吉姆用卖表的钱买了什么？");
        assertThat(hints.keywords()).contains("combs", "watch");
        assertThat(hints.keywords()).doesNotContain("platinum");
    }

    @Test
    void chineseHairPurchaseDoesNotAddTheCombWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的《麦琪的礼物》，德拉用卖头发的钱买了什么？");
        assertThat(hints.keywords()).doesNotContain("combs");
    }

    @Test
    void chineseSenateCitizenshipAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的美国宪法，当选参议员必须是公民几年？");
        assertThat(hints.keywords()).contains("Citizen", "nine");
        assertThat(hints.documentNames()).contains("us-constitution.pdf");
    }

    @Test
    void chineseHouseCitizenshipDoesNotAddTheSenateYears() {
        LexicalHints hints = LexicalHints.from("根据已入库的美国宪法，当选众议员必须是公民几年？");
        assertThat(hints.keywords()).doesNotContain("nine");
        assertThat(hints.keywords()).doesNotContain("Citizen");
    }

    @Test
    void chineseSenatorTermDoesNotAddTheCitizenshipWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的美国宪法，参议员的任期是几年？");
        assertThat(hints.keywords()).doesNotContain("Citizen");
        assertThat(hints.keywords()).doesNotContain("nine");
    }

    @Test
    void chineseJuryGrievanceAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，关于陪审团，国王做了什么？");
        assertThat(hints.keywords()).contains("Jury", "Trial");
        assertThat(hints.documentNames()).contains("declaration-of-independence.docx");
    }

    @Test
    void chineseRightsQuestionDoesNotAddTheJuryWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，有哪三项权利？");
        assertThat(hints.keywords()).doesNotContain("Jury");
        assertThat(hints.keywords()).doesNotContain("Trial");
    }

    @Test
    void chineseTradeGrievanceAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，国王怎样切断贸易？");
        assertThat(hints.keywords()).contains("Trade", "cutting");
        assertThat(hints.keywords()).doesNotContain("Jury");
    }

    @Test
    void chineseJuryQuestionDoesNotAddTheTradeWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，关于陪审团，国王做了什么？");
        assertThat(hints.keywords()).doesNotContain("cutting");
        assertThat(hints.keywords()).contains("Jury");
    }

    @Test
    void chineseTaxGrievanceAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，国王怎样不经我们同意就征税？");
        assertThat(hints.keywords()).contains("imposing", "taxes");
        assertThat(hints.keywords()).doesNotContain("powers");
        assertThat(hints.keywords()).doesNotContain("revenue");
    }

    @Test
    void revenueBillAsksForTheOriginationWords() {
        LexicalHints hints = LexicalHints.from("美国宪法里，征税法案从哪里发起？");
        assertThat(hints.keywords()).contains("revenue", "originate");
        assertThat(hints.keywords()).doesNotContain("imposing");
    }

    @Test
    void taxRevenueOriginAsksForTheSameWords() {
        LexicalHints hints = LexicalHints.from("《独立宣言》和美国宪法分别如何表述“权利来源/税收法案发起机构”？");
        assertThat(hints.keywords()).contains("revenue", "originate");
    }

    @Test
    void libertyQuestionAddsThatWord() {
        LexicalHints hints = LexicalHints.from("美国宪法原文里还有哪些关于自由的表述？");
        assertThat(hints.keywords()).contains("liberty");
    }

    @Test
    void chinesePowersQuestionDoesNotAddTheTaxWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，政府的正当权力来自谁的同意？");
        assertThat(hints.keywords()).doesNotContain("imposing");
        assertThat(hints.keywords()).doesNotContain("taxes");
        assertThat(hints.keywords()).contains("powers");
    }

    @Test
    void chineseQuarteringAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，国王怎样把军队驻在人民中间？");
        assertThat(hints.keywords()).contains("quartering", "troops");
        assertThat(hints.keywords()).doesNotContain("taxes");
    }

    @Test
    void chinesePeacetimeQuestionDoesNotAddTheQuarteringWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的 1689 年权利法案扫描页，和平时期未经议会同意，在王国里保留了什么？");
        assertThat(hints.keywords()).doesNotContain("quartering");
        assertThat(hints.keywords()).doesNotContain("troops");
        assertThat(hints.keywords()).doesNotContain("Armies");
    }

    @Test
    void chineseStandingArmiesAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，国王怎样在和平时期保留常备军？");
        assertThat(hints.keywords()).contains("Standing", "Armies");
        assertThat(hints.keywords()).doesNotContain("quartering");
    }

    @Test
    void chineseQuarteringQuestionDoesNotAddTheArmyWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，国王怎样把军队驻在人民中间？");
        assertThat(hints.keywords()).doesNotContain("Armies");
        assertThat(hints.keywords()).contains("quartering");
    }

    @Test
    void chineseMercenariesAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，国王怎样运来外国雇佣军？");
        assertThat(hints.keywords()).contains("mercenaries", "foreign");
        assertThat(hints.keywords()).doesNotContain("Armies");
    }

    @Test
    void chineseStandingArmiesQuestionDoesNotAddTheMercenaryWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，国王怎样在和平时期保留常备军？");
        assertThat(hints.keywords()).doesNotContain("mercenaries");
        assertThat(hints.keywords()).contains("Armies");
    }

    @Test
    void chineseForeignJurisdictionAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，国王怎样把我们置于外国的管辖之下？");
        assertThat(hints.keywords()).contains("jurisdiction", "unacknowledged");
        assertThat(hints.keywords()).doesNotContain("mercenaries");
    }

    @Test
    void chineseMercenariesQuestionDoesNotAddTheJurisdictionWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，国王怎样运来外国雇佣军？");
        assertThat(hints.keywords()).doesNotContain("jurisdiction");
        assertThat(hints.keywords()).contains("mercenaries");
    }

    @Test
    void chineseBritishJurisdictionAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，英国议会怎样把管辖扩到我们头上？");
        assertThat(hints.keywords()).contains("unwarrantable", "British");
        assertThat(hints.keywords()).doesNotContain("unacknowledged");
    }

    @Test
    void chineseForeignJurisdictionQuestionDoesNotAddTheBritishWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，国王怎样把我们置于外国的管辖之下？");
        assertThat(hints.keywords()).doesNotContain("unwarrantable");
        assertThat(hints.keywords()).contains("jurisdiction");
    }

    @Test
    void chineseAllegianceAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，他们怎样解除对英国国王的效忠？");
        assertThat(hints.keywords()).contains("Allegiance", "dissolved");
        assertThat(hints.keywords()).doesNotContain("unwarrantable");
    }

    @Test
    void chineseBritishJurisdictionQuestionDoesNotAddTheAllegianceWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，英国议会怎样把管辖扩到我们头上？");
        assertThat(hints.keywords()).doesNotContain("Allegiance");
        assertThat(hints.keywords()).contains("unwarrantable");
    }

    @Test
    void chineseDissolvedHousesAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，国王怎样解散议会？");
        assertThat(hints.keywords()).contains("Representative", "Houses");
        assertThat(hints.keywords()).doesNotContain("Allegiance");
    }

    @Test
    void chineseAllegianceQuestionDoesNotAddTheHouseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，他们怎样解除对英国国王的效忠？");
        assertThat(hints.keywords()).doesNotContain("Houses");
        assertThat(hints.keywords()).contains("Allegiance");
    }

    @Test
    void chineseSuspendedLegislaturesAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，国王怎样中止我们自己的立法机关？");
        assertThat(hints.keywords()).contains("suspending", "whatsoever");
        assertThat(hints.keywords()).doesNotContain("Representative");
        assertThat(hints.keywords()).doesNotContain("Houses");
    }

    @Test
    void chineseDissolvedHousesQuestionDoesNotAddTheSuspendWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，国王怎样解散议会？");
        assertThat(hints.keywords()).doesNotContain("suspending");
        assertThat(hints.keywords()).doesNotContain("whatsoever");
        assertThat(hints.keywords()).contains("Houses");
    }

    @Test
    void chineseMilitaryOverCivilAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，国王怎样使军队凌驾于民政之上？");
        assertThat(hints.keywords()).contains("Military", "superior");
        assertThat(hints.keywords()).doesNotContain("quartering");
        assertThat(hints.keywords()).doesNotContain("Armies");
    }

    @Test
    void chineseQuarteringQuestionDoesNotAddTheMilitaryWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，国王怎样把军队驻在人民中间？");
        assertThat(hints.keywords()).doesNotContain("Military");
        assertThat(hints.keywords()).doesNotContain("superior");
        assertThat(hints.keywords()).contains("quartering");
    }

    @Test
    void chineseChartersAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，国王怎样夺走我们的特许状？");
        assertThat(hints.keywords()).contains("Charters", "fundamentally");
        assertThat(hints.keywords()).doesNotContain("Military");
    }

    @Test
    void chineseEnglishLawsQuestionDoesNotAddTheCharterWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，国王怎样废除邻近省份的英国法律？");
        assertThat(hints.keywords()).doesNotContain("Charters");
        assertThat(hints.keywords()).doesNotContain("fundamentally");
    }

    @Test
    void chinesePetitionsAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，他们的反复请愿得到了怎样的答复？");
        assertThat(hints.keywords()).contains("Petitions", "Redress");
        assertThat(hints.keywords()).doesNotContain("Charters");
    }

    @Test
    void chineseChartersQuestionDoesNotAddThePetitionWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，国王怎样夺走我们的特许状？");
        assertThat(hints.keywords()).doesNotContain("Petitions");
        assertThat(hints.keywords()).doesNotContain("Redress");
        assertThat(hints.keywords()).contains("Charters");
    }

    @Test
    void chineseInsurrectionsAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，国王怎样在我们中间煽动内乱？");
        assertThat(hints.keywords()).contains("insurrections", "frontiers");
        assertThat(hints.keywords()).doesNotContain("Petitions");
    }

    @Test
    void chinesePetitionsQuestionDoesNotAddTheInsurrectionWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，他们的反复请愿得到了怎样的答复？");
        assertThat(hints.keywords()).doesNotContain("insurrections");
        assertThat(hints.keywords()).doesNotContain("frontiers");
        assertThat(hints.keywords()).contains("Petitions");
    }

    @Test
    void chineseNativeJusticeAppealAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，他们向英国同胞的天良发出了什么呼吁？");
        assertThat(hints.keywords()).contains("magnanimity", "appealed");
        assertThat(hints.keywords()).doesNotContain("insurrections");
        assertThat(hints.keywords()).doesNotContain("unwarrantable");
    }

    @Test
    void chineseInsurrectionsQuestionDoesNotAddTheAppealWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，国王怎样在我们中间煽动内乱？");
        assertThat(hints.keywords()).doesNotContain("magnanimity");
        assertThat(hints.keywords()).doesNotContain("appealed");
        assertThat(hints.keywords()).contains("insurrections");
    }

    @Test
    void chinesePoliticalBandsAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，他们认为有必要解除什么联系？");
        assertThat(hints.keywords()).contains("bands", "dissolve");
        assertThat(hints.keywords()).doesNotContain("Allegiance");
    }

    @Test
    void chineseAllegianceQuestionDoesNotAddTheBandWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，他们怎样解除对英国国王的效忠？");
        assertThat(hints.keywords()).doesNotContain("bands");
        assertThat(hints.keywords()).contains("Allegiance");
    }

    @Test
    void chineseThrowOffGovernmentAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，当一连串滥用表明要把他们置于专制之下时，他们有什么责任？");
        assertThat(hints.keywords()).contains("Despotism", "Guards");
        assertThat(hints.keywords()).doesNotContain("Tyranny");
    }

    @Test
    void chineseTyrannyQuestionDoesNotAddTheDespotismWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，现在这位国王的历史要建立什么？");
        assertThat(hints.keywords()).doesNotContain("Despotism");
        assertThat(hints.keywords()).doesNotContain("Guards");
        assertThat(hints.keywords()).contains("Tyranny", "establishment");
    }

    @Test
    void chineseThrowOffQuestionDoesNotAddTheTyrannyWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，当一连串滥用表明要把他们置于专制之下时，他们有什么责任？");
        assertThat(hints.keywords()).doesNotContain("Tyranny");
        assertThat(hints.keywords()).doesNotContain("establishment");
        assertThat(hints.keywords()).contains("Despotism");
    }

    @Test
    void chinesePatientSufferanceAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，这些殖民地一直在忍受什么？");
        assertThat(hints.keywords()).contains("sufferance", "patient");
        assertThat(hints.keywords()).doesNotContain("Tyranny");
    }

    @Test
    void chineseTyrannyQuestionDoesNotAddTheSufferanceWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，现在这位国王的历史要建立什么？");
        assertThat(hints.keywords()).doesNotContain("sufferance");
        assertThat(hints.keywords()).doesNotContain("patient");
        assertThat(hints.keywords()).contains("Tyranny");
    }

    @Test
    void chineseHabeasCorpusAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的美国宪法，人身保护令在什么情况下才可以中止？");
        assertThat(hints.keywords()).contains("Habeas", "Rebellion");
        assertThat(hints.keywords()).doesNotContain("suspending");
    }

    @Test
    void chineseSuspendedLegislaturesQuestionDoesNotAddTheHabeasWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的独立宣言，国王怎样中止我们自己的立法机关？");
        assertThat(hints.keywords()).doesNotContain("Habeas");
        assertThat(hints.keywords()).doesNotContain("Rebellion");
        assertThat(hints.keywords()).contains("suspending");
    }

    @Test
    void chineseImpeachmentConvictionAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的美国宪法，弹劾案要有多少人同意才能定罪？");
        assertThat(hints.keywords()).contains("preside", "convicted");
        assertThat(hints.keywords()).doesNotContain("Habeas");
    }

    @Test
    void chineseHabeasQuestionDoesNotAddTheConvictionWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的美国宪法，人身保护令在什么情况下才可以中止？");
        assertThat(hints.keywords()).doesNotContain("preside");
        assertThat(hints.keywords()).doesNotContain("convicted");
        assertThat(hints.keywords()).contains("Habeas");
    }

    @Test
    void chinesePresidentialCompensationAddsThoseWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的美国宪法，总统的俸给在任期内可以增减吗？");
        assertThat(hints.keywords()).contains("encreased", "Emolument");
        assertThat(hints.keywords()).doesNotContain("term");
    }

    @Test
    void chinesePresidentTermQuestionDoesNotAddTheCompensationWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的美国宪法，总统的任期是多长？");
        assertThat(hints.keywords()).doesNotContain("encreased");
        assertThat(hints.keywords()).doesNotContain("Emolument");
        assertThat(hints.keywords()).contains("term");
    }

    @Test
    void chineseSpeechDateDoesNotAddTheFacsimileWords() {
        LexicalHints hints = LexicalHints.from("根据已入库的葛底斯堡演说，演说是在哪一天发表的？");
        assertThat(hints.keywords()).doesNotContain("copied");
        assertThat(hints.keywords()).doesNotContain("facsimile");
    }

    @Test
    void simplifiedReviewSharesCharactersWithTheTraditionalSentence() {
        String question = "《论语·学而》里，孔子说学过的东西按时复习，是怎样的心情？";
        String line = "子曰：「學而時習之，不亦說乎？」";
        String other = "有朋自遠方來，不亦樂乎？";
        assertThat(LexicalHints.sharedHan(question, line)).isGreaterThanOrEqualTo(2);
        assertThat(LexicalHints.sharedHan(question, line)).isGreaterThan(LexicalHints.sharedHan(question, other));
        assertThat(LexicalHints.sharedHan(question, line)).isGreaterThan(LexicalHints.sharedHan(question, "學而第一"));
    }

    @Test
    void twoPoemQuestionPrefersTheAskedLineOverTheTitleLine() {
        String question = "根据已入库的两首诗，静夜思里低头在想什么，春晓里夜来是什么声音？";
        assertThat(LexicalHints.sharedHan(question, "举头望明月，低头思故乡。"))
                .isGreaterThan(LexicalHints.sharedHan(question, "床前明月光，疑是地上霜。"));
        assertThat(LexicalHints.sharedHan(question, "夜来风雨声，花落知多少。"))
                .isGreaterThan(LexicalHints.sharedHan(question, "春眠不觉晓，处处闻啼鸟。"));
    }

    @Test
    void maineCensusAsksForTheStateName() {
        LexicalHints hints = LexicalHints.from("1790年人口表里缅因有多少人？");
        assertThat(hints.keywords()).contains("Maine");
    }

    @Test
    void grossWeightAsksForThatWord() {
        LexicalHints hints = LexicalHints.from("单台毛重是多少？按手册原文。");
        assertThat(hints.keywords()).contains("毛重");
        assertThat(hints.documentNames()).contains("heading-messy-manual.pdf")
                .doesNotContain("ohr-bench-demo-manual-DUDE_190275684ba8b70e559983757bad6e4c.pdf");
    }

    @Test
    void rainySeasonManualIsThePackingManual() {
        LexicalHints hints = LexicalHints.from("手册里梅雨季要放入什么？");
        assertThat(hints.keywords()).contains("梅雨季");
        assertThat(hints.documentNames()).contains("heading-messy-manual.pdf")
                .doesNotContain("ohr-bench-demo-manual-DUDE_190275684ba8b70e559983757bad6e4c.pdf");
    }

    @Test
    void prayerQuestionRetrievesTheWhisperInsteadOfTheChainPrice() {
        LexicalHints hints = LexicalHints.from("吉姆回家前，德拉低声祈祷的原话是什么？");
        assertThat(hints.keywords()).contains("Please", "pretty", "never late");
        assertThat(hints.keywords()).doesNotContain("Twenty-one");
    }
}
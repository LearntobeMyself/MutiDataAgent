package com.mutidataagent.ask;

import java.time.Year;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rewrites multi-turn follow-ups into standalone questions before clarification / RAG / SQL.
 * <p>
 * Borrowed ideas (small local port, no heavy deps):
 * <ul>
 *   <li>LangChain {@code create_history_aware_retriever} / ConversationalRetrievalChain:
 *       rewrite the latest turn into a standalone question using chat history.</li>
 *   <li>ChatQA / CQR (CANARD, QReCC): conversational query rewriting so retrieval and
 *       NL2SQL see a self-contained question.</li>
 *   <li>CREAD / CQR4CQA: treat coreference + rewrite as one step; we keep a cheap
 *       rule rewrite for Chinese ellipsis (最+小/大…, 那呢, 还有呢) and bind to the
 *       last answered {@code resolvedQuestion}.</li>
 * </ul>
 * Pronoun and year-shift rules from the original resolver are preserved.
 * Plural pronouns {@code 他们/她们/它们} bind to the last SQL group entity
 * (e.g. 艺术家) so 「他们有多少作品」becomes a standalone album-count question.
 * <p>
 * Critical: never append a Chinese fragment onto an English prior question
 * (e.g. {@code "...support的最小是多少?"} is forbidden). Swap EN/CN superlatives
 * in-place, or rebuild a clean same-language standalone question.
 */
public final class FollowUpResolver {

    private static final Pattern YEAR = Pattern.compile("(?:19|20)\\d{2}");
    private static final Pattern YEAR_REPLACE = Pattern.compile(
            "(?:年份|年度)?(?:改成|换成|改到)\\s*((?:19|20)\\d{2})");
    private static final Pattern HE = Pattern.compile("(?<![其吉])他(?!们)");
    private static final Pattern SHE = Pattern.compile("她(?!们)");
    /** Plural they — not covered by HE/SHE which explicitly exclude 们. */
    private static final Pattern THEY = Pattern.compile("他们|她们|它们");
    /**
     * Follow-ups that point at the concrete multi-row result from a prior turn
     * (「刚刚找出来的那10个」), not a fresh ranking like ORDER BY … LIMIT 10.
     */
    private static final Pattern PRIOR_RESULT_SET = Pattern.compile(
            "(?:我说是)?(?:你)?"
                    + "(?:"
                    + "(?:刚刚|刚才|上面|前面|上次|先前)(?:找(?:出来|到)|列(?:出来|出)|查(?:出来|出)|返回|选出|挑出)?(?:的)?(?:那|这)(\\d+)?个"
                    + "|"
                    + "(?:找(?:出来|到)|列(?:出来|出)|查(?:出来|出)|返回|选出|挑出)(?:的)?(?:那|这)(\\d+)?个"
                    + "|"
                    + "(?:那|这)(\\d+)个"
                    + ")");

    /** Explicitly another conversation — do not fill slots from the current session. */
    private static final Pattern PRIOR_SESSION = Pattern.compile(
            "上一场对话|上一次对话|上一会话|上一轮会话|上一场会话");

    /**
     * Concrete country names (longer first). Used to bind 那个国家/该国 in-session
     * and to refuse guessing when the user pointed at a country that was never named.
     */
    private static final String[] COUNTRY_NAMES = {
            "United Kingdom", "United States", "Czech Republic",
            "USA", "Canada", "Germany", "France", "Brazil", "Portugal",
            "Australia", "Austria", "Belgium", "Denmark", "Finland", "India",
            "Ireland", "Italy", "Netherlands", "Norway", "Poland", "Spain",
            "Sweden", "Hungary", "Argentina", "Chile",
            "英国", "美国", "加拿大", "德国", "法国", "巴西", "葡萄牙",
            "澳大利亚", "奥地利", "比利时", "丹麦", "芬兰", "印度",
            "爱尔兰", "意大利", "荷兰", "挪威", "波兰", "西班牙",
            "瑞典", "匈牙利", "阿根廷", "智利"
    };

    /** 「那个」followed by a noun that is not a person referent. */
    private static final Pattern THAT_NOT_PERSON = Pattern.compile(
            "那个(?=国家|手册|文档|说明书|资料)");

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    /** Chinese superlative used in elliptic follow-ups like 「那最小的是」. */
    private static final Pattern COMPARATIVE = Pattern.compile(
            "最(?:小|大|高|低|短|长|多|少|强|弱|远|近|快|慢|贵|便宜|好|坏)");
    private static final Pattern COMPARATIVE_IN_TOPIC = Pattern.compile(
            "最(?:小|大|高|低|短|长|多|少|强|弱|远|近|快|慢|贵|便宜|好|坏)");

    /** English superlatives / extremes commonly swapped in follow-ups. */
    private static final Pattern EN_SUPERLATIVE = Pattern.compile(
            "(?i)\\b(?:maximum|minimum|max|min|farthest|furthest|nearest|closest|"
                    + "largest|smallest|highest|lowest|longest|shortest|most|least)\\b");

    /**
     * Short elliptic turns that should inherit the previous topic rather than
     * hit ClarificationChecker as "missing 对象".
     * Allows a short noun (范围/距离/…) between 的 and 是: 「那最小的范围是」.
     */
    private static final Pattern ELLIPTIC_SHORT = Pattern.compile(
            "^(?:那|这|还有|再|然后|另外)?"
                    + "(?:最(?:小|大|高|低|短|长|多|少|强|弱|远|近|快|慢|贵|便宜|好|坏)+"
                    + "(?:的(?:范围|距离|值|数|量|版|版本|尺寸)?)?"
                    + "(?:是谁|是什么|是多少|是|呢|吗)?"
                    + "|呢|多少|哪个|哪一个|哪位|怎么样|如何|还有呢|还有吗|继续|同上)"
                    + "[？?。.!！]*$");

    private static final Set<String> SQL_DOMAIN = Set.of(
            "发票", "客户", "艺术家", "专辑", "歌曲", "员工", "增长率", "同比", "环比",
            "销售额", "播放列表", "曲目", "介质", "作品", "音乐家", "歌手", "乐队");

    /** 疑问词：自带疑问词 + 对象词的句子是完整问句，不是省略式追问。 */
    private static final Pattern WH_WORD = Pattern.compile("哪|什么|多少|几|谁");
    private static final Set<String> DOC_DOMAIN = Set.of(
            "蓝牙", "bluetooth", "speaker", "扬声器", "手册", "说明书", "文档",
            "防潮", "无线", "充电", "耳机", "portable", "bt ");

    /**
     * Group nouns that plural 他们/她们/它们 can bind to, from the last SQL topic.
     * Longer / more specific cues first.
     */
    private static final String[] GROUP_ENTITIES = {
            "发票明细", "播放列表", "音乐类型", "媒体类型",
            "艺术家", "音乐家", "歌手", "乐队",
            "客户", "员工", "专辑", "歌曲", "曲目", "发票"
    };

    /** Canonical display form for group entities (音乐家/歌手 → 艺术家). */
    private static final Map<String, String> GROUP_CANONICAL = Map.of(
            "音乐家", "艺术家",
            "歌手", "艺术家",
            "乐队", "艺术家",
            "曲目", "歌曲");

    /** Chinese comparative → polarity bucket used for EN/CN antonym swap. */
    private static final Map<String, String> CN_POLARITY = Map.ofEntries(
            Map.entry("最小", "min"), Map.entry("最低", "min"), Map.entry("最短", "min"),
            Map.entry("最少", "min"), Map.entry("最弱", "min"), Map.entry("最近", "min"),
            Map.entry("最慢", "min"), Map.entry("最便宜", "min"), Map.entry("最坏", "min"),
            Map.entry("最大", "max"), Map.entry("最高", "max"), Map.entry("最长", "max"),
            Map.entry("最多", "max"), Map.entry("最强", "max"), Map.entry("最远", "max"),
            Map.entry("最快", "max"), Map.entry("最贵", "max"), Map.entry("最好", "max"));

    /** EN token (lowercase) → polarity. */
    private static final Map<String, String> EN_POLARITY = Map.ofEntries(
            Map.entry("maximum", "max"), Map.entry("max", "max"), Map.entry("farthest", "max"),
            Map.entry("furthest", "max"), Map.entry("largest", "max"), Map.entry("highest", "max"),
            Map.entry("longest", "max"), Map.entry("most", "max"),
            Map.entry("minimum", "min"), Map.entry("min", "min"), Map.entry("nearest", "min"),
            Map.entry("closest", "min"), Map.entry("smallest", "min"), Map.entry("lowest", "min"),
            Map.entry("shortest", "min"), Map.entry("least", "min"));

    /**
     * Preferred EN replacement when forcing a polarity onto an existing EN token family.
     * Key = matched lowercase token; value[0]=max form, value[1]=min form.
     */
    private static final Map<String, String[]> EN_PAIR = Map.ofEntries(
            Map.entry("maximum", new String[]{"maximum", "minimum"}),
            Map.entry("minimum", new String[]{"maximum", "minimum"}),
            Map.entry("max", new String[]{"max", "min"}),
            Map.entry("min", new String[]{"max", "min"}),
            Map.entry("farthest", new String[]{"farthest", "nearest"}),
            Map.entry("furthest", new String[]{"furthest", "nearest"}),
            Map.entry("nearest", new String[]{"farthest", "nearest"}),
            Map.entry("closest", new String[]{"farthest", "closest"}),
            Map.entry("largest", new String[]{"largest", "smallest"}),
            Map.entry("smallest", new String[]{"largest", "smallest"}),
            Map.entry("highest", new String[]{"highest", "lowest"}),
            Map.entry("lowest", new String[]{"highest", "lowest"}),
            Map.entry("longest", new String[]{"longest", "shortest"}),
            Map.entry("shortest", new String[]{"longest", "shortest"}),
            Map.entry("most", new String[]{"most", "least"}),
            Map.entry("least", new String[]{"most", "least"}));

    private static final Map<String, String[]> CN_PAIR = Map.ofEntries(
            Map.entry("最大", new String[]{"最大", "最小"}),
            Map.entry("最小", new String[]{"最大", "最小"}),
            Map.entry("最高", new String[]{"最高", "最低"}),
            Map.entry("最低", new String[]{"最高", "最低"}),
            Map.entry("最长", new String[]{"最长", "最短"}),
            Map.entry("最短", new String[]{"最长", "最短"}),
            Map.entry("最多", new String[]{"最多", "最少"}),
            Map.entry("最少", new String[]{"最多", "最少"}),
            Map.entry("最强", new String[]{"最强", "最弱"}),
            Map.entry("最弱", new String[]{"最强", "最弱"}),
            Map.entry("最远", new String[]{"最远", "最近"}),
            Map.entry("最近", new String[]{"最远", "最近"}),
            Map.entry("最快", new String[]{"最快", "最慢"}),
            Map.entry("最慢", new String[]{"最快", "最慢"}),
            Map.entry("最贵", new String[]{"最贵", "最便宜"}),
            Map.entry("最便宜", new String[]{"最贵", "最便宜"}),
            Map.entry("最好", new String[]{"最好", "最坏"}),
            Map.entry("最坏", new String[]{"最好", "最坏"}));

    private FollowUpResolver() {
    }

    public static String resolve(String question, List<ConversationTurn> history) {
        if (question == null || history == null || history.isEmpty()) {
            return question;
        }
        String text = question.trim();
        String scopeReset = ScopeResetFollowUp.rewrite(text, history);
        if (scopeReset != null) {
            return scopeReset;
        }
        text = applyReferents(text, history);
        text = rewriteSpendRanking(text);
        // Concrete prior result set beats plural/ellipsis heuristics and TOP-N reinterpretation.
        if (shouldBindPriorResultSet(text, history)) {
            String bound = bindPriorResultSet(text, history);
            if (bound != null && !bound.isBlank()) {
                return bound;
            }
        }
        text = applyPluralGroup(text, history);

        String switched = rewriteNamedObjectFollowUp(text);
        if (switched != null) {
            return switched;
        }
        String ranked = rewriteWhoHasMost(text, history);
        if (ranked != null) {
            return ranked;
        }
        String otherVersion = rewriteOtherVersion(text, history);
        if (otherVersion != null) {
            return otherVersion;
        }
        String documentFollow = rewriteDocumentFollowUp(text, history);
        if (documentFollow != null) {
            return documentFollow;
        }

        String shifted = shiftYear(text, history);
        if (shifted != null) {
            return shifted;
        }
        String edited = rewriteConstraintEdit(text, history);
        if (edited != null) {
            return edited;
        }
        if (addsFilter(text)) {
            String previous = lastSqlQuestion(history);
            if (previous != null && !text.contains(previous)) {
                return previous + "。" + text;
            }
        }

        if (looksBareTotal(text) && !isClearNewTopic(text, history)) {
            String totalRewrite = rewriteBareTotal(text, history);
            if (totalRewrite != null && !totalRewrite.isBlank()) {
                return totalRewrite;
            }
        }
        if (looksElliptic(text) && !isClearNewTopic(text, history)) {
            String rewritten = rewriteEllipsis(text, history);
            if (rewritten != null && !rewritten.isBlank()) {
                return rewritten;
            }
        }
        return text;
    }

    /**
     * 「专辑呢？」承接上一轮的计数方式，改问这个对象有多少。
     */
    static String rewriteNamedObjectFollowUp(String followUp) {
        if (followUp == null) {
            return null;
        }
        String core = followUp.trim().replaceAll("[？?。.!！]+$", "");
        return switch (core) {
            case "专辑呢", "专辑", "唱片呢", "唱片" -> "一共有多少张专辑？";
            case "歌曲呢", "歌曲", "曲目呢", "曲目" -> "一共有多少首歌曲？";
            case "客户呢", "客户", "顾客呢", "顾客" -> "一共有多少位客户？";
            case "发票呢", "发票" -> "一共有多少张发票？";
            case "艺术家呢", "艺术家" -> "一共有多少位艺术家？";
            case "员工呢", "员工" -> "一共有多少位员工？";
            default -> null;
        };
    }

    /**
     * 「谁最多？」不要去数姓名表本身。按最近提到的对象，改成谁的专辑、歌曲或发票最多。
     */
    static String rewriteWhoHasMost(String followUp, List<ConversationTurn> history) {
        if (followUp == null || history == null || history.isEmpty()) {
            return null;
        }
        String core = followUp.trim().replaceAll("[？?。.!！]+$", "");
        if (!core.matches("(?:谁|哪位|哪个|哪一个)最[多少]")) {
            return null;
        }
        boolean least = core.contains("最少");
        String object = latestObject(history);
        if ("歌曲".equals(object) || "曲目".equals(object)) {
            return least ? "哪位艺术家的歌曲数量最少？" : "哪位艺术家的歌曲数量最多？";
        }
        if ("客户".equals(object) || "发票".equals(object)) {
            return least ? "哪位客户的发票总额最低？" : "哪位客户的发票总额最高？";
        }
        if ("员工".equals(object)) {
            return least ? "哪位员工的发票数量最少？" : "哪位员工的发票数量最多？";
        }
        if (object == null) {
            return null;
        }
        return least ? "哪位艺术家的专辑数量最少？" : "哪位艺术家的专辑数量最多？";
    }

    /**
     * After a manual/RAG turn, 「它 / 其中 / 回到刚才那个手册」stay on the document,
     * even if a later SQL turn switched the domain.
     */
    static String rewriteDocumentFollowUp(String followUp, List<ConversationTurn> history) {
        if (followUp == null || history == null || history.isEmpty()) {
            return null;
        }
        String text = followUp.trim();
        String prior = lastDocumentQuestion(history);
        if (prior == null) {
            return null;
        }
        boolean resume = (text.contains("回到") || text.contains("接着手册") || text.contains("继续手册"))
                && (text.contains("手册") || text.contains("文档") || text.contains("说明书"));
        if (resume) {
            return "根据已经入库的说明书回答：" + manualHint(prior) + text + "。不要查数据库。";
        }
        if (sqlNewerThanDocument(history)) {
            return null;
        }
        if (containsAny(text, SQL_DOMAIN)) {
            return null;
        }
        boolean it = text.contains("它") && !text.contains("它们");
        boolean those = text.contains("其中") || text.contains("播放") || text.contains("不用无线");
        if (!(it || those) || text.length() > 36) {
            return null;
        }
        return "根据已经入库的说明书回答：" + manualHint(prior) + text + "。不要查数据库。";
    }

    private static String manualHint(String prior) {
        if (prior.contains("音箱")) {
            return "音箱手册。";
        }
        if (prior.contains("手册") || prior.contains("说明书")) {
            return "这份说明书。";
        }
        return "";
    }

    private static boolean sqlNewerThanDocument(List<ConversationTurn> history) {
        int lastSql = -1;
        int lastDoc = -1;
        for (int i = 0; i < history.size(); i++) {
            ConversationTurn turn = history.get(i);
            if (turn == null) {
                continue;
            }
            if (turn.sqlSummary() != null && !turn.sqlSummary().isBlank()) {
                lastSql = i;
            }
            if ((turn.documentSummary() != null && !turn.documentSummary().isBlank())
                    || looksDocumentQuestion(firstNonBlank(turn.resolvedQuestion(), turn.question()))) {
                lastDoc = i;
            }
        }
        return lastSql > lastDoc;
    }

    private static boolean looksDocumentQuestion(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        return containsAny(text, DOC_DOMAIN) || text.contains("手册") || text.contains("说明书")
                || text.contains("文档");
    }

    /**
     * 刚查过说明书后再问「还有别的版本吗」，继续查这份资料，不要改去问数据库缺了哪个对象。
     */
    static String rewriteOtherVersion(String followUp, List<ConversationTurn> history) {
        if (followUp == null || history == null || history.isEmpty()) {
            return null;
        }
        String text = followUp.trim();
        boolean whatElse = text.contains("还有")
                && (text.contains("别的") || text.contains("其他") || text.contains("什么") || text.contains("没有"));
        if (!whatElse || text.length() > 24) {
            return null;
        }
        String prior = lastDocumentQuestion(history);
        if (prior == null) {
            return null;
        }
        boolean aboutVersion = text.contains("版本") || prior.contains("版本") || prior.contains("蓝牙")
                || prior.contains("音箱") || prior.contains("手册");
        if (!aboutVersion) {
            return null;
        }
        return "根据已经入库的说明书回答：" + prior
                + "。还有没有其他版本？如果资料里只写了一个版本，就说明只有这一个，不要查数据库。";
    }

    public static String documentPopulationQuestion(String question) {
        if (!historicalPopulation(question)) {
            return null;
        }
        return "根据已入库文档回答，不要查数据库：" + question.trim()
                + "。如果文档没有这个地方或这个数字，就直接说明文档里没有写出。";
    }

    private static boolean historicalPopulation(String text) {
        if (text == null) {
            return false;
        }
        boolean people = text.contains("多少人") || text.contains("人数") || text.contains("人口");
        if (!people) {
            return false;
        }
        if (text.contains("客户") || text.contains("员工") || text.contains("艺术家") || text.contains("发票")) {
            return false;
        }
        return text.contains("人口") || text.contains("普查") || text.contains("各州")
                || text.contains("加利")
                || text.matches("(?s).*(?<!\\d)(?:17[89]\\d|18\\d\\d)年.*");
    }

    public static boolean asksToTranslatePrevious(String question) {
        if (question == null) {
            return false;
        }
        String text = question.trim();
        if (text.length() > 40 || !text.contains("翻译")) {
            return false;
        }
        return text.contains("上一") || text.contains("上句") || text.contains("刚才")
                || text.contains("刚刚") || text.contains("中文") || text.contains("英文");
    }

    public static String previousAnswer(List<ConversationTurn> history) {
        if (history == null) {
            return null;
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            ConversationTurn turn = history.get(i);
            if (turn == null) {
                continue;
            }
            if (!blank(turn.answerText())) {
                return turn.answerText().trim();
            }
            if (!blank(turn.documentSummary())) {
                return turn.documentSummary().trim();
            }
            if (!blank(turn.sqlSummary())) {
                return turn.sqlSummary().trim();
            }
        }
        return null;
    }

    private static String latestObject(List<ConversationTurn> history) {
        for (int i = history.size() - 1; i >= 0; i--) {
            ConversationTurn turn = history.get(i);
            if (turn == null) {
                continue;
            }
            String object = objectIn(firstNonBlank(turn.question(), turn.resolvedQuestion()));
            if (object != null) {
                return object;
            }
        }
        return null;
    }

    private static String objectIn(String text) {
        if (text == null) {
            return null;
        }
        if (text.contains("专辑") || text.contains("唱片")) {
            return "专辑";
        }
        if (text.contains("歌曲") || text.contains("曲目")) {
            return "歌曲";
        }
        if (text.contains("客户") || text.contains("顾客")) {
            return "客户";
        }
        if (text.contains("发票")) {
            return "发票";
        }
        if (text.contains("员工")) {
            return "员工";
        }
        if (text.contains("艺术家") || text.contains("歌手") || text.contains("乐队")) {
            return "艺术家";
        }
        return null;
    }

    private static String lastDocumentQuestion(List<ConversationTurn> history) {
        if (history == null || history.isEmpty()) {
            return null;
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            ConversationTurn turn = history.get(i);
            if (turn == null || blank(turn.documentSummary()) || blank(turn.resolvedQuestion())) {
                continue;
            }
            return turn.resolvedQuestion().trim();
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            ConversationTurn turn = history.get(i);
            if (turn == null) {
                continue;
            }
            String topic = firstNonBlank(turn.resolvedQuestion(), turn.question());
            if (looksDocumentQuestion(topic)) {
                return topic.trim();
            }
        }
        return null;
    }

    /**
     * Short follow-ups that only ask for a global total of the prior topic.
     * Covers 「我要的是总数 / 要汇总 / 加总一下 / 总共有多少个」 etc.
     * Visible to AskService so clarification does not swallow a rewritten total.
     */
    public static boolean looksBareTotal(String question) {
        if (question == null) {
            return false;
        }
        String text = question.trim();
        if (text.isEmpty() || text.length() > 36) {
            return false;
        }
        // Strip trailing punctuation for matching.
        String core = text.replaceAll("[？?。.!！\s]+$", "");
        if (core.isEmpty()) {
            return false;
        }
        // Explicit "I want the total / summary" without naming an entity.
        if (core.matches("(?i)(?:那|这|就|还|请|帮我|给我|我要|我想要|我需要)?"
                + "(?:的是|要的是|要|是)?"
                + "(?:总数|总数量|汇总|合计|总计|加总|总和)"
                + "(?:数字|结果|值)?"
                + "(?:呢|吧|啊|呀)?")) {
            return true;
        }
        if (core.matches("(?i)(?:汇总|合计|总计|加总|总数)(?:一下|下|来|出来)?")) {
            return true;
        }
        // Classic count ellipsis: 总共有多少个 / 一共多少 / 有多少了
        if (core.matches("(?i)(?:总共|一共|合计|总计)?(?:有)?(?:多少|几)(?:个|张|首|条|人|本|位)?(?:了)?")) {
            return true;
        }
        if (core.matches("(?i)(?:总数|总共有多少|一共有多少|合计多少|总共多少|一共多少).{0,10}")) {
            return true;
        }
        return false;
    }

    /**
     * Turn "总共有多少个" into a standalone global-total question using the
     * last SQL topic (albums / tracks / customers / invoices…).
     */
    static String rewriteBareTotal(String followUp, List<ConversationTurn> history) {
        if (history == null || history.isEmpty()) {
            return null;
        }
        // Prefer newest SQL/resolved turns; also peek at answers that listed a breakdown
        // so 「我要的是总数」 recovers after a mistaken per-entity GROUP BY reply.
        for (int i = history.size() - 1; i >= 0; i--) {
            ConversationTurn turn = history.get(i);
            if (turn == null) {
                continue;
            }
            String topic = detectCountableTopic(firstNonBlank(
                    turn.resolvedQuestion(), turn.question(), turn.sqlSummary(), turn.documentSummary()));
            if (topic != null) {
                return "所有" + topic + "的总数";
            }
        }
        return null;
    }

    private static String firstNonBlank(String... parts) {
        if (parts == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p != null && !p.isBlank()) {
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append(p.trim());
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static String detectCountableTopic(String prior) {
        if (prior == null || prior.isBlank()) {
            return null;
        }
        String p = prior.toLowerCase(java.util.Locale.ROOT);
        // Measure words / entities that a "总数" follow-up usually wants.
        if (prior.contains("专辑") || prior.contains("作品") || p.contains("album")
                || prior.contains("张专辑") || prior.contains("AlbumCount")
                || prior.contains("album_count")) {
            return "专辑";
        }
        if (prior.contains("曲目") || prior.contains("歌曲") || prior.contains("曲子") || p.contains("track")
                || prior.contains("首歌")) {
            return "曲目";
        }
        if (prior.contains("客户") || p.contains("customer")) {
            return "客户";
        }
        if (prior.contains("发票") || p.contains("invoice")) {
            return "发票";
        }
        if (prior.contains("员工") || p.contains("employee")) {
            return "员工";
        }
        if (prior.contains("艺术家") || prior.contains("歌手") || prior.contains("音乐家")
                || prior.contains("乐队") || p.contains("artist")) {
            // Pure headcount of artists → artist total; artist+works already caught above.
            if ((prior.contains("多少") || prior.contains("几") || prior.contains("数量") || prior.contains("人数"))
                    && (prior.contains("艺术家") || prior.contains("歌手") || prior.contains("人") || prior.contains("位"))
                    && !prior.contains("专辑") && !prior.contains("作品") && !prior.contains("album")) {
                return "艺术家";
            }
            // Default after artist-related SQL: album corpus is the usual "作品" total.
            return "专辑";
        }
        return null;
    }

    private static String lastResolvedQuestion(List<ConversationTurn> history) {
        for (int i = history.size() - 1; i >= 0; i--) {
            ConversationTurn turn = history.get(i);
            if (turn != null && turn.resolvedQuestion() != null && !turn.resolvedQuestion().isBlank()) {
                return turn.resolvedQuestion().trim();
            }
        }
        return null;
    }

    /**
     * 最近一次问句里点名的拉丁字母主语（Audioslave / Aisha Duo）。
     * 纠正轮保存的 resolvedQuestion 就是被纠正的原问题，所以能跨过「我没说 AC/DC」这一层。
     */
    private static String latestNamedSubject(List<ConversationTurn> history) {
        if (history == null) {
            return null;
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            ConversationTurn turn = history.get(i);
            if (turn == null) {
                continue;
            }
            String text = turn.resolvedQuestion() != null && !turn.resolvedQuestion().isBlank()
                    ? turn.resolvedQuestion()
                    : turn.question();
            String name = namedSubjectOf(text);
            if (name != null) {
                return name;
            }
        }
        return null;
    }

    /** 问句以拉丁字母名字开头时取出该名字；「那这个乐队…」这种没有名字的问句返回 null。 */
    static String namedSubjectOf(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String trimmed = text.trim();
        if (trimmed.contains(".pdf") || trimmed.contains("文档") || trimmed.contains("手册")
                || trimmed.contains("说明书") || countryMention(trimmed) != null) {
            return null;
        }
        int firstCjk = -1;
        for (int i = 0; i < trimmed.length(); i++) {
            if (Character.UnicodeScript.of(trimmed.charAt(i)) == Character.UnicodeScript.HAN) {
                firstCjk = i;
                break;
            }
        }
        if (firstCjk <= 0) {
            return null;
        }
        String head = trimmed.substring(0, firstCjk).trim()
                .replaceAll("^[\\s“\"'（(【\\[]+", "")
                .replaceAll("[\\s，,。:：、；;）)】\\]]+$", "")
                .trim();
        if (head.isEmpty() || head.length() > 48) {
            return null;
        }
        long letters = head.chars().filter(Character::isLetter).count();
        return letters >= 3 ? head : null;
    }

    /** Visible for tests and AskService diagnostics. */
    public static boolean looksElliptic(String question) {
        if (question == null) {
            return false;
        }
        String text = question.trim();
        if (text.isEmpty()) {
            return false;
        }
        if (asksAboutOwnObject(text)) {
            // 「哪张专辑包含的曲目最多」自带对象和疑问词，是完整问句；
            // 末尾的「最多」只是排序词，不能当作承接上一轮的尾巴，否则会被改写成上一问的对象。
            return false;
        }
        if (text.length() <= 24 && ELLIPTIC_SHORT.matcher(text).matches()) {
            return true;
        }
        if (text.length() <= 16 && COMPARATIVE.matcher(text).find()) {
            return true;
        }
        return text.length() <= 24
                && COMPARATIVE.matcher(text).find()
                && (text.startsWith("那")
                || text.startsWith("这")
                || text.contains("的是")
                || text.contains("范围")
                || text.endsWith("呢")
                || text.endsWith("呢？")
                || text.endsWith("吗")
                || text.endsWith("吗？")
                || text.endsWith("是")
                || text.endsWith("是？"));
    }

    /** Unbound 他/她 (not 他们/其他/吉他). Empty-session 「她买了多少」must clarify who. */
    public static boolean hasDanglingPersonPronoun(String question) {
        if (question == null || question.isBlank()) {
            return false;
        }
        return dangling(SHE, question) || dangling(HE, question);
    }

    /** 「Aisha Duo这个人」是同位语，对象已经写在名字里；「这个人买了多少」才算缺对象。 */
    public static boolean hasDanglingPersonAppositive(String question) {
        if (question == null || question.isBlank()) {
            return false;
        }
        Matcher matcher = PERSON_APPOSITIVE.matcher(question);
        while (matcher.find()) {
            if (ownsSubject(question, matcher.start())) {
                return true;
            }
        }
        return false;
    }

    /** 「Aisha Duo他是谁」这类：拉丁字母名字已经点明对象，后面的 他/她 只是回指该名字。 */
    public static boolean namesLatinSubject(String question) {
        if (question == null || question.isBlank()) {
            return false;
        }
        String text = question.trim();
        int firstCjk = -1;
        for (int i = 0; i < text.length(); i++) {
            if (Character.UnicodeScript.of(text.charAt(i)) == Character.UnicodeScript.HAN) {
                firstCjk = i;
                break;
            }
        }
        if (firstCjk <= 0) {
            return false;
        }
        long letters = text.substring(0, firstCjk).chars()
                .filter(c -> (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z'))
                .count();
        return letters >= 2;
    }

    private static boolean dangling(Pattern pronoun, String text) {
        Matcher matcher = pronoun.matcher(text);
        while (matcher.find()) {
            if (!followsLatinName(text, matcher.start())) {
                return true;
            }
        }
        return false;
    }

    /** True when the turn uses 他们/她们/它们 and may need the last SQL group. */
    public static boolean hasPluralPronoun(String question) {
        if (question == null || question.isBlank()) {
            return false;
        }
        return THEY.matcher(question.trim()).find();
    }


    /** True when the user points at the prior multi-row result set. */
    public static boolean refersToPriorResultSet(String question) {
        if (question == null || question.isBlank()) {
            return false;
        }
        String text = question.trim();
        if (PRIOR_RESULT_SET.matcher(text).find()) {
            return true;
        }
        if ((text.contains("这些") || text.contains("那些") || text.contains("上述") || text.contains("刚才")
                || text.contains("刚刚") || text.contains("上面"))
                && (text.contains("个") || text.contains("位") || text.contains("艺术家")
                || text.contains("客户") || text.contains("专辑") || text.contains("歌曲")
                || text.contains("曲目") || text.contains("作品"))) {
            return true;
        }
        return false;
    }

    static boolean shouldBindPriorResultSet(String question, List<ConversationTurn> history) {
        ConversationTurn turn = lastResultSetTurn(history);
        if (turn == null || !turn.hasResultEntities()) {
            return false;
        }
        if (refersToPriorResultSet(question)) {
            return true;
        }
        return hasPluralPronoun(question) && turn.resultEntities().size() >= 2;
    }

    static ConversationTurn lastResultSetTurn(List<ConversationTurn> history) {
        if (history == null || history.isEmpty()) {
            return null;
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            ConversationTurn turn = history.get(i);
            if (turn != null && turn.hasResultEntities()) {
                return turn;
            }
        }
        return null;
    }

    /**
     * Rewrite follow-ups so NL2SQL is constrained to the prior entity names
     * (IN-list semantics) instead of inventing a new ORDER BY … LIMIT N ranking.
     */
    static String bindPriorResultSet(String question, List<ConversationTurn> history) {
        ConversationTurn turn = lastResultSetTurn(history);
        if (turn == null || !turn.hasResultEntities()) {
            return null;
        }
        java.util.List<String> names = new java.util.ArrayList<>(turn.resultEntities());
        java.util.regex.Matcher matcher = PRIOR_RESULT_SET.matcher(question == null ? "" : question);
        if (matcher.find()) {
            String nText = null;
            for (int g = 1; g <= matcher.groupCount(); g++) {
                if (matcher.group(g) != null) {
                    nText = matcher.group(g);
                    break;
                }
            }
            if (nText != null) {
                try {
                    int n = Integer.parseInt(nText);
                    if (n > 0 && n < names.size()) {
                        names = names.subList(0, n);
                    }
                } catch (NumberFormatException ignored) {
                    // keep full list
                }
            }
        }
        String kind = resultSetKindLabel(turn, question);
        String joined = String.join("、", names);
        String measure = detectResultSetMeasure(question, kind);
        return "仅统计以下" + kind + "（共" + names.size() + "个：" + joined
                + "）的" + measure
                + "。必须用姓名/名称 IN 上述名单（或等价 JOIN 条件）限定，"
                + "禁止重新按数量 ORDER BY … LIMIT 另取前N名。";
    }

    private static String resultSetKindLabel(ConversationTurn turn, String question) {
        String q = ((question == null ? "" : question) + " "
                + (turn.resolvedQuestion() == null ? "" : turn.resolvedQuestion())).toLowerCase(Locale.ROOT);
        String resolved = turn.resolvedQuestion() == null ? "" : turn.resolvedQuestion();
        if (resolved.contains("客户") || q.contains("customer")) {
            return "客户";
        }
        if (resolved.contains("专辑") || (q.contains("album") && !resolved.contains("艺术家"))) {
            return "专辑";
        }
        if (resolved.contains("歌曲") || resolved.contains("曲目") || q.contains("track")) {
            return "曲目";
        }
        if (resolved.contains("艺术家") || resolved.contains("歌手") || resolved.contains("音乐家")
                || resolved.contains("乐队") || q.contains("artist")
                || "person".equals(turn.referentKind())) {
            return "艺术家";
        }
        return "实体";
    }

    private static String detectResultSetMeasure(String question, String kind) {
        String q = question == null ? "" : question;
        if (q.contains("作品") || q.contains("专辑")) {
            return "专辑总数";
        }
        if (q.contains("歌曲") || q.contains("曲目") || q.contains("首歌")) {
            return "曲目总数";
        }
        if (q.contains("发票")) {
            return "发票总数";
        }
        if (q.contains("多少") || q.contains("共有") || q.contains("总共") || q.contains("合计")) {
            if ("艺术家".equals(kind)) {
                return "专辑总数";
            }
            return "总数";
        }
        return "相关统计";
    }


    /**
     * Bind plural pronouns to the last SQL group entity and map 作品 → 专辑
     * when the group is artists. Produces a clean Chinese standalone question;
     * never concatenates onto an English prior.
     */
    static String applyPluralGroup(String question, List<ConversationTurn> history) {
        if (question == null || history == null || history.isEmpty()) {
            return question;
        }
        String text = question.trim();
        boolean hasThey = THEY.matcher(text).find();
        boolean hasWorks = text.contains("作品");
        if (!hasThey && !hasWorks) {
            return text;
        }
        String entity = lastGroupEntity(history);
        if (entity == null) {
            return text;
        }
        if (hasThey) {
            String country = lastCountry(history);
            String replacement = country != null && ("客户".equals(entity) || "发票".equals(entity))
                    ? "这些" + country + entity
                    : "这些" + entity;
            text = THEY.matcher(text).replaceAll(Matcher.quoteReplacement(replacement));
            // 「这些这些艺术家」if user already wrote 这些
            text = text.replace("这些这些", "这些");
        }
        if (hasWorks && isArtistGroup(entity)) {
            text = rewriteWorksAsAlbums(text);
        }
        return text;
    }

    static String lastGroupEntity(List<ConversationTurn> history) {
        // Prefer last SQL question so mixed doc (BT speaker) history does not steal the bind.
        String topic = lastSqlQuestion(history);
        if (topic == null || topic.isBlank()) {
            topic = lastTopicQuestion(history);
        }
        if (topic == null || topic.isBlank()) {
            return null;
        }
        for (String cue : GROUP_ENTITIES) {
            if (topic.contains(cue)) {
                return GROUP_CANONICAL.getOrDefault(cue, cue);
            }
        }
        return null;
    }

    private static boolean isArtistGroup(String entity) {
        return "艺术家".equals(entity);
    }

    /**
     * Chinook: an artist's 「作品」are albums (Album via ArtistId), not a free-text field.
     */
    private static String rewriteWorksAsAlbums(String text) {
        String out = text;
        out = out.replace("有多少部作品", "有多少张专辑");
        out = out.replace("有多少个作品", "有多少张专辑");
        out = out.replace("有多少作品", "有多少张专辑");
        out = out.replace("多少部作品", "多少张专辑");
        out = out.replace("多少个作品", "多少张专辑");
        out = out.replace("多少作品", "多少张专辑");
        out = out.replace("作品数量", "专辑数量");
        out = out.replace("的作品", "的专辑");
        // leftover bare 作品 after the phrases above
        if (out.contains("作品") && out.contains("专辑")) {
            // already rewritten primary phrase
        } else if (out.contains("作品")) {
            out = out.replace("作品", "专辑");
        }
        return out;
    }

    public static String context(List<ConversationTurn> history) {
        return context(history, null);
    }

    /**
     * 只有当前这一轮确实在承接上一轮时，才把会话事实交给模型。
     * 新问题（「Aisha Duo这个人是谁」）不再继承上一轮的结果集和摘要，
     * 否则回答会把没问到的实体（AC/DC）也写进去。
     */
    public static String context(List<ConversationTurn> history, String question) {
        if (history == null || history.isEmpty()) {
            return null;
        }
        if (question != null && !question.isBlank() && !carriesPriorTurn(question)) {
            return null;
        }
        StringBuilder text = new StringBuilder();
        for (ConversationTurn turn : history) {
            if (turn.referent() != null && !turn.referent().isBlank()) {
                String label = "album".equals(turn.referentKind()) ? "这个专辑" : "那个人";
                text.append(label).append("是").append(turn.referent()).append('\n');
            }
            if (turn.sqlSummary() != null && !turn.sqlSummary().isBlank()) {
                text.append("数据库：").append(turn.sqlSummary());
                if (turn.resolvedQuestion() != null && !turn.resolvedQuestion().isBlank()) {
                    text.append("（").append(turn.resolvedQuestion().replace('\n', ' ')).append("）");
                }
                text.append('\n');
            }
            if (turn.hasResultEntities()) {
                text.append("上一轮结果集（必须沿用，禁止重新按指标排名另取前N）：")
                        .append(String.join("、", turn.resultEntities()))
                        .append('\n');
            }
            if (turn.documentSummary() != null && !turn.documentSummary().isBlank()) {
                text.append("文档：").append(turn.documentSummary()).append('\n');
            }
        }
        String rendered = text.toString().trim();
        return rendered.isEmpty() ? null : rendered;
    }

    /**
     * True when the turn delegates to the prior turn (pronoun, ellipsis, filter edit,
     * prior result set, named document). A self-contained new question gets no session facts.
     */
    static boolean carriesPriorTurn(String question) {
        if (question == null || question.isBlank()) {
            return true;
        }
        String text = question.trim();
        if (hasDanglingPersonPronoun(text) || hasPluralPronoun(text)
                || looksElliptic(text) || looksBareTotal(text)
                || refersToPriorResultSet(text) || addsFilter(text)) {
            return true;
        }
        if (text.contains("这些客户") || text.contains("那些客户")) {
            return true;
        }
        if (pointsBackWithAppositive(text)) {
            return true;
        }
        return text.contains("刚才") || text.contains("刚刚") || text.contains("上面")
                || text.contains("前面") || text.contains("其中")
                || text.contains("手册") || text.contains("说明书") || text.contains("文档")
                || text.contains("它");
    }

    /** 「这个人/那个专辑」只有在句首或引导词后才是在承接上一轮；名字后面的同位语不算。 */
    private static boolean pointsBackWithAppositive(String text) {
        for (Pattern pattern : List.of(PERSON_APPOSITIVE, BAND_APPOSITIVE, ALBUM_APPOSITIVE)) {
            Matcher matcher = pattern.matcher(text);
            while (matcher.find()) {
                if (ownsSubject(text, matcher.start())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String applyReferents(String question, List<ConversationTurn> history) {
        String text = bindCountry(question, history);
        text = bindOrdinalPick(text, history);
        String person = lastReferent(history, "person");
        String album = lastReferent(history, "album");
        String latest = lastAnyReferent(history);
        if (person != null) {
            // 「Aisha Duo这个人是谁」里的「这个人」是新主语的同位语，不是上一轮的指代。
            text = bindPhrase(text, PERSON_APPOSITIVE, person);
            text = bindPronoun(text, HE, person);
            text = bindPronoun(text, SHE, person);
        }
        // 「那这个乐队的专辑」这类：上一轮问的是 Audioslave 这种只出现在问句里的名字，
        // 结果只有计数列，没有可存进 referent 的实体列，所以要回问句里取主语。
        String band = person != null ? person : latestNamedSubject(history);
        if (band != null) {
            text = bindPhrase(text, BAND_APPOSITIVE, band);
        }
        if (album != null) {
            text = bindPhrase(text, ALBUM_APPOSITIVE, album);
        }
        if (latest != null) {
            text = replaceBareThat(text, latest);
        }
        return text;
    }

    /** 客户/人 的同位语指代；只有句首或引导词后才绑定上一轮的实体。 */
    private static final Pattern PERSON_APPOSITIVE =
            Pattern.compile("这位客户|那位客户|这个客户|那个客户|这个人|那个人");
    private static final Pattern ALBUM_APPOSITIVE = Pattern.compile("这个专辑|这张专辑|那张专辑");
    /** 「这个乐队/这个歌手」——上一轮实体只写在问句里（计数结果没有名字列）时也要能接上。 */
    private static final Pattern BAND_APPOSITIVE = Pattern.compile(
            "这个乐队|这支乐队|那个乐队|那支乐队|这个组合|这个歌手|这位歌手|这个艺术家|这位艺术家|这个艺人");

    /** 「第一位 / 第二张」这种按名次回指上一轮结果集。 */
    private static final Pattern ORDINAL_PICK = Pattern.compile(
            "^(?:那|这|那么)?第\\s*([一二三四五六七八九十两\\d]{1,3})\\s*(位|个|名|张|首|条)"
                    + "(?:艺术家|歌手|客户|员工|专辑|曲目|歌曲|发票)?(.*)$");

    /** 上一轮问题里「专辑数量最多的10位…」这样的统计口径。 */
    private static final Pattern PRIOR_METRIC = Pattern.compile(
            "([\\p{IsHan}A-Za-z]{2,10}?)(?:最多|最少|最高|最低|最大|最小)");

    /** 「最多的10位艺术家」里被排名的对象类型。 */
    private static final Pattern RESULT_KIND = Pattern.compile(
            "(?:最多|最少|最高|最低|最大|最小)的\\s*(?:\\d+\\s*)?(?:位|个|名|张|首|条)?\\s*([\\p{IsHan}A-Za-z]{2,8})");

    /**
     * 「第一位有多少张专辑？」→「Iron Maiden有多少张专辑？」；
     * 「第二位呢？」→「Led Zeppelin的专辑数量是多少？」。
     * 只在上一轮确实有结果集、且名次与结果类型对得上时改写。
     */
    private static String bindOrdinalPick(String question, List<ConversationTurn> history) {
        if (question == null || question.isBlank()) {
            return question;
        }
        Matcher matcher = ORDINAL_PICK.matcher(question.trim());
        if (!matcher.matches()) {
            return question;
        }
        ConversationTurn turn = lastResultSetTurn(history);
        if (turn == null || !turn.hasResultEntities() || turn.resultEntities().size() < 2) {
            return question;
        }
        int rank = rankOf(matcher.group(1));
        if (rank <= 0 || rank > turn.resultEntities().size()) {
            return question;
        }
        String unit = matcher.group(2);
        String kind = entityKindOf(turn.resolvedQuestion());
        if (kind == null) {
            kind = resultSetKindLabel(turn, question);
        }
        boolean people = kind.contains("客户") || kind.contains("艺术家") || kind.contains("员工")
                || kind.contains("歌手") || kind.contains("音乐家") || kind.contains("乐队");
        boolean other = kind.contains("专辑") || kind.contains("曲目") || kind.contains("歌曲")
                || kind.contains("发票") || kind.contains("播放列表");
        boolean unitFits = "个".equals(unit)
                || (people && ("位".equals(unit) || "名".equals(unit)))
                || (other && ("张".equals(unit) || "首".equals(unit) || "条".equals(unit)));
        if (!unitFits) {
            return question;
        }
        String entity = turn.resultEntities().get(rank - 1);
        String rest = matcher.group(3) == null ? "" : matcher.group(3).trim();
        String bare = rest.replaceAll("[的了吗呢？?。！!\\s]", "");
        if (bare.isEmpty()) {
            String metric = metricPhrase(turn.resolvedQuestion());
            if (metric == null) {
                return question;
            }
            return entity + "的" + metric + "是多少？";
        }
        return entity + rest;
    }

    private static String entityKindOf(String priorQuestion) {
        if (priorQuestion == null || priorQuestion.isBlank()) {
            return null;
        }
        Matcher matcher = RESULT_KIND.matcher(priorQuestion);
        if (!matcher.find()) {
            return null;
        }
        return matcher.group(1);
    }

    private static String metricPhrase(String priorQuestion) {
        if (priorQuestion == null || priorQuestion.isBlank()) {
            return null;
        }
        Matcher matcher = PRIOR_METRIC.matcher(priorQuestion);
        if (!matcher.find()) {
            return null;
        }
        String metric = matcher.group(1);
        int cut = metric.indexOf("的");
        if (cut > 0) {
            metric = metric.substring(cut + 1);
        }
        return metric.isBlank() ? null : metric;
    }

    private static int rankOf(String raw) {
        String text = raw == null ? "" : raw.trim();
        if (text.matches("\\d{1,3}")) {
            return Integer.parseInt(text);
        }
        return switch (text) {
            case "一" -> 1;
            case "两", "二" -> 2;
            case "三" -> 3;
            case "四" -> 4;
            case "五" -> 5;
            case "六" -> 6;
            case "七" -> 7;
            case "八" -> 8;
            case "九" -> 9;
            case "十" -> 10;
            default -> text.length() == 2 && text.charAt(0) == '十'
                    ? 10 + rankOf(text.substring(1))
                    : text.length() == 2 && text.charAt(1) == '十'
                    ? rankOf(text.substring(0, 1)) * 10
                    : -1;
        };
    }

    /**
     * 指代前面允许出现的引导词。去掉它们后仍有内容，说明这句话已经写了自己的主语，
     * 再绑定上一轮实体就会把两个实体粘成一个（「Aisha DuoAC/DC是谁」）。
     */
    private static final String[] PRONOUN_LEAD_INS = {
            "我只问", "我问的是", "我要问", "我想知道", "问一下", "请问", "想问",
            "刚才", "刚刚", "上面", "前面", "之前", "上次", "先前", "其中",
            "那么", "然后", "另外", "还有", "所以", "那", "这", "就", "还", "也"
    };

    private static String bindPhrase(String text, Pattern pattern, String replacement) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        Matcher matcher = pattern.matcher(text);
        StringBuilder bound = new StringBuilder();
        int last = 0;
        while (matcher.find()) {
            if (!ownsSubject(text, matcher.start())) {
                continue;
            }
            bound.append(text, last, matcher.start()).append(replacement);
            last = matcher.end();
        }
        bound.append(text.substring(last));
        return bound.toString();
    }

    private static String bindPronoun(String text, Pattern pronoun, String replacement) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        Matcher matcher = pronoun.matcher(text);
        StringBuilder bound = new StringBuilder();
        int last = 0;
        while (matcher.find()) {
            if (followsLatinName(text, matcher.start())) {
                continue;
            }
            bound.append(text, last, matcher.start()).append(replacement);
            last = matcher.end();
        }
        bound.append(text.substring(last));
        return bound.toString();
    }

    /** True when only lead-in words sit before the pronoun, so it still points at the prior turn. */
    private static boolean ownsSubject(String text, int at) {
        return stripLeadIns(text.substring(0, at)).isEmpty();
    }

    private static boolean followsLatinName(String text, int at) {
        int i = at - 1;
        while (i >= 0 && Character.isWhitespace(text.charAt(i))) {
            i--;
        }
        if (i < 0) {
            return false;
        }
        char c = text.charAt(i);
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
    }

    private static String stripLeadIns(String before) {
        String rest = before.trim();
        boolean changed = true;
        while (changed) {
            changed = false;
            for (String lead : PRONOUN_LEAD_INS) {
                if (rest.startsWith(lead)) {
                    rest = rest.substring(lead.length()).trim();
                    changed = true;
                }
            }
        }
        return rest.replaceAll("^[，,。:：、\\s]+|[，,。:：、\\s]+$", "");
    }

    /**
     * Bind 那个国家 / 该国 to the last country in this session.
     * 「上一场对话」is an explicit other-session pointer and must stay unbound.
     */
    static String bindCountry(String question, List<ConversationTurn> history) {
        if (question == null) {
            return question;
        }
        String text = question;
        if (refersToPriorSession(text)) {
            return text;
        }
        if (countryMention(text) != null) {
            return text;
        }
        if (!danglingCountryReference(text)) {
            return text;
        }
        String country = lastCountry(history);
        if (country == null) {
            return text;
        }
        return text.replace("那个国家", country)
                .replace("这个国家", country)
                .replace("该国", country);
    }

    /** True when the user points at a country that this turn never names. */
    public static boolean danglingCountryReference(String question) {
        if (question == null || question.isBlank()) {
            return false;
        }
        String text = question.trim();
        if (text.contains("那个国家") || text.contains("这个国家") || text.contains("该国")) {
            return true;
        }
        return refersToPriorSession(text) && text.contains("国家");
    }

    /** Dangling country pointer with no concrete name in the same sentence. */
    public static boolean danglingUnboundCountry(String question) {
        return danglingCountryReference(question) && countryMention(question) == null;
    }

    public static boolean refersToPriorSession(String question) {
        return question != null && PRIOR_SESSION.matcher(question).find();
    }

    static String lastCountry(List<ConversationTurn> history) {
        if (history == null || history.isEmpty()) {
            return null;
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            ConversationTurn turn = history.get(i);
            if (turn == null) {
                continue;
            }
            String found = countryMention(turn.sqlSummary());
            if (found == null) {
                found = countryMention(turn.resolvedQuestion());
            }
            if (found == null) {
                found = countryMention(turn.question());
            }
            if (found == null) {
                found = countryMention(turn.answerText());
            }
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    public static String countryMention(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String found = null;
        int at = Integer.MAX_VALUE;
        for (String name : COUNTRY_NAMES) {
            int idx = indexOfCountry(text, name);
            if (idx < 0) {
                continue;
            }
            if (idx < at || (idx == at && found != null && name.length() > found.length())) {
                at = idx;
                found = text.substring(idx, idx + name.length());
            }
        }
        return found;
    }

    private static int indexOfCountry(String text, String name) {
        if (name.chars().allMatch(c -> c < 128)) {
            Matcher matcher = Pattern.compile("(?i)\\b" + Pattern.quote(name) + "\\b").matcher(text);
            return matcher.find() ? matcher.start() : -1;
        }
        return text.indexOf(name);
    }

    /**
     * 「消费前三」is a money ranking, not a row-count ranking.
     */
    static String rewriteSpendRanking(String text) {
        if (text == null) {
            return null;
        }
        boolean top = text.contains("前三") || text.contains("前3") || text.toLowerCase(Locale.ROOT).contains("top 3");
        if (!top || !text.contains("客户")) {
            return text;
        }
        if (!text.contains("消费") && !text.contains("花费")) {
            return text;
        }
        if (text.contains("总额") || text.contains("金额")) {
            return text;
        }
        return text.replace("消费", "发票总额").replace("花费", "发票总额");
    }

    /** Replace 那个, but keep 那个国家 / 那个手册 so they are not swallowed by a person name. */
    private static String replaceBareThat(String text, String latest) {
        if (text == null || latest == null) {
            return text;
        }
        String placeholder = "\0THAT_NOUN\0";
        String protectedNouns = THAT_NOT_PERSON.matcher(text).replaceAll(placeholder);
        Matcher matcher = Pattern.compile("那个").matcher(protectedNouns);
        StringBuilder replaced = new StringBuilder();
        int last = 0;
        while (matcher.find()) {
            if (!ownsSubject(protectedNouns, matcher.start())) {
                continue;
            }
            replaced.append(protectedNouns, last, matcher.start()).append(latest);
            last = matcher.end();
        }
        replaced.append(protectedNouns.substring(last));
        return replaced.toString().replace(placeholder, "那个");
    }

    private static String rewriteEllipsis(String followUp, List<ConversationTurn> history) {
        String topic = lastTopicQuestion(history);
        if (topic == null || topic.isBlank()) {
            return null;
        }
        Matcher comparative = COMPARATIVE.matcher(followUp);
        if (comparative.find()) {
            return applyComparative(topic, comparative.group(), followUp);
        }
        if (followUp.matches("^(还有呢|还有吗|继续|同上|呢)[？?。.!！]*$")) {
            return ensureQuestionMark(topic);
        }
        if (followUp.matches("^(多少|哪个|哪一个|哪位|怎么样|如何)[？?。.!！]*$")) {
            String bare = followUp.replaceAll("[？?。.!！]+$", "");
            if (mostlyLatin(topic)) {
                return ensureQuestionMark(focusEnglishClause(topic));
            }
            return ensureQuestionMark(stripTrailingAsk(topic) + bare);
        }
        return null;
    }

    /**
     * Swap superlative polarity inside the prior topic. Never glue Chinese onto English.
     */
    static String applyComparative(String topic, String comparative, String followUp) {
        String polarity = CN_POLARITY.getOrDefault(comparative, "min");
        String swapped = swapToPolarity(topic, polarity, comparative);
        if (swapped != null) {
            if (followUp.contains("谁") && !swapped.contains("谁") && !mostlyLatin(swapped)) {
                swapped = stripTrailingAsk(swapped)
                        .replaceAll("(是多少|是什么|是)$", "")
                        + "是谁";
            }
            return ensureQuestionMark(swapped);
        }
        // No existing superlative: rebuild cleanly in the topic's language.
        if (mostlyLatin(topic)) {
            return ensureQuestionMark(rebuildEnglishWithPolarity(topic, polarity));
        }
        String base = stripTrailingAsk(topic);
        if (base.matches(".*(?:是多少|是什么|有多大|多大)$")) {
            return ensureQuestionMark(base.replaceFirst("(是多少|是什么|有多大|多大)$", comparative + "$1"));
        }
        if (followUp.contains("谁")) {
            return ensureQuestionMark(base + comparative + "是谁");
        }
        return ensureQuestionMark(base + "的" + comparative + "是多少");
    }

    private static String swapToPolarity(String topic, String polarity, String cnComparative) {
        // Prefer English swap when topic has EN superlatives (covers the screenshot bug).
        Matcher en = EN_SUPERLATIVE.matcher(topic);
        if (en.find()) {
            String matched = en.group();
            String key = matched.toLowerCase(Locale.ROOT);
            String[] pair = EN_PAIR.get(key);
            if (pair != null) {
                String replacement = "max".equals(polarity) ? pair[0] : pair[1];
                replacement = matchCase(matched, replacement);
                String result = en.replaceFirst(Matcher.quoteReplacement(replacement));
                // Drop trailing ", and …" clause when the follow-up is about range polarity only.
                result = focusEnglishClause(result);
                return result;
            }
        }
        Matcher cn = COMPARATIVE_IN_TOPIC.matcher(topic);
        if (cn.find()) {
            String matched = cn.group();
            // If user named an explicit Chinese comparative (最小), prefer that token when
            // the topic's antonym pair would use 最近 for 最远 — but 最小 is clearer for 「范围」.
            String replacement = cnComparative;
            String[] pair = CN_PAIR.get(matched);
            if (pair != null && CN_POLARITY.getOrDefault(cnComparative, "").equals(
                    CN_POLARITY.getOrDefault(matched, "x"))) {
                // Same polarity already — keep topic comparative.
                replacement = matched;
            } else if (pair != null && !"最小".equals(cnComparative) && !"最大".equals(cnComparative)) {
                replacement = "max".equals(polarity) ? pair[0] : pair[1];
            } else if (pair != null && ("最小".equals(cnComparative) || "最大".equals(cnComparative))) {
                // Prefer 最小/最大 over 最近/最远 when user said 最小/最大.
                replacement = cnComparative;
            }
            return cn.replaceFirst(Matcher.quoteReplacement(replacement));
        }
        return null;
    }

    /**
     * When prior English Q is compound ("…range…, and what Bluetooth version…"),
     * keep the clause that carries the swapped extreme so RAG focuses on min/max range.
     */
    private static String focusEnglishClause(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        int and = indexOfIgnoreCase(trimmed, ", and ");
        if (and < 0) {
            and = indexOfIgnoreCase(trimmed, " and what ");
        }
        if (and > 20 && EN_SUPERLATIVE.matcher(trimmed.substring(0, and)).find()) {
            return trimmed.substring(0, and).trim();
        }
        return trimmed;
    }

    private static String rebuildEnglishWithPolarity(String topic, String polarity) {
        String focus = focusEnglishClause(stripTrailingAsk(topic));
        // "What is the wireless range of X" → "What is the minimum wireless range of X"
        Matcher m = Pattern.compile("(?i)^(what is the )(.+)$").matcher(focus);
        if (m.matches()) {
            String adj = "max".equals(polarity) ? "maximum " : "minimum ";
            String rest = m.group(2);
            if (!EN_SUPERLATIVE.matcher(rest).find()) {
                return m.group(1) + adj + rest;
            }
        }
        String adj = "max".equals(polarity) ? "maximum" : "minimum";
        return "What is the " + adj + " value for: " + focus;
    }

    private static String matchCase(String original, String replacement) {
        if (original.equals(original.toUpperCase(Locale.ROOT))) {
            return replacement.toUpperCase(Locale.ROOT);
        }
        if (!original.isEmpty() && Character.isUpperCase(original.charAt(0))) {
            return Character.toUpperCase(replacement.charAt(0)) + replacement.substring(1);
        }
        return replacement;
    }

    private static int indexOfIgnoreCase(String haystack, String needle) {
        return haystack.toLowerCase(Locale.ROOT).indexOf(needle.toLowerCase(Locale.ROOT));
    }

    /**
     * True for English (or mostly-English) questions. Chinese questions that only
     * embed a Latin product name (e.g. Portable BT Speaker无线距离是多少) must
     * stay on the Chinese rewrite path — do not treat them as English.
     */
    static boolean mostlyLatin(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        int latin = 0;
        int cjk = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')) {
                latin++;
            } else if (Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN) {
                cjk++;
            }
        }
        if (cjk == 0) {
            return latin >= 8;
        }
        // Allow a tiny amount of CJK noise only when the sentence is clearly English.
        String lower = text.strip().toLowerCase(Locale.ROOT);
        boolean englishCue = lower.startsWith("what ") || lower.startsWith("how ")
                || lower.startsWith("is ") || lower.startsWith("does ")
                || lower.startsWith("what's");
        return englishCue && latin >= 20 && cjk <= 2;
    }

    /**
     * Light topic-switch guard: a longer follow-up that clearly jumps SQL ↔ document
     * domains should not inherit the previous topic. Pure elliptic shorts never count
     * as a new topic on their own.
     */
    /**
     * 自带业务对象词 + 疑问词 = 完整问句（「哪张专辑包含的曲目最多」「哪些客户买过」）。
     * 这类句子不承接上一轮的尾巴，末尾的「最多/最少」只是排序词。
     */
    static boolean asksAboutOwnObject(String text) {
        return text != null && WH_WORD.matcher(text).find() && containsAny(text, SQL_DOMAIN);
    }

    static boolean isClearNewTopic(String followUp, List<ConversationTurn> history) {
        if (followUp == null || history == null || history.isEmpty()) {
            return true;
        }
        String text = followUp.trim();
        if (looksElliptic(text) && text.length() <= 24) {
            return false;
        }
        // Plural pronoun follow-ups bind to the last SQL group, not a new topic.
        if (hasPluralPronoun(text) && lastGroupEntity(history) != null) {
            return false;
        }
        String topic = lastTopicQuestion(history);
        if (topic == null || topic.isBlank()) {
            return true;
        }
        if (text.length() <= 16) {
            return false;
        }
        boolean textSql = containsAny(text, SQL_DOMAIN);
        boolean textDoc = containsAny(text.toLowerCase(Locale.ROOT), DOC_DOMAIN);
        boolean topicSql = containsAny(topic, SQL_DOMAIN);
        boolean topicDoc = containsAny(topic.toLowerCase(Locale.ROOT), DOC_DOMAIN);
        if (textSql && topicDoc && !topicSql && !textDoc) {
            return true;
        }
        if (textDoc && topicSql && !textSql && !topicDoc) {
            return true;
        }
        return false;
    }

    static String lastTopicQuestion(List<ConversationTurn> history) {
        if (history == null || history.isEmpty()) {
            return null;
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            ConversationTurn turn = history.get(i);
            if (blank(turn.resolvedQuestion())) {
                continue;
            }
            if (!blank(turn.sqlSummary()) || !blank(turn.documentSummary())) {
                return turn.resolvedQuestion().trim();
            }
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            ConversationTurn turn = history.get(i);
            if (blank(turn.resolvedQuestion())) {
                continue;
            }
            if (blank(turn.sqlSummary())
                    && blank(turn.documentSummary())
                    && blank(turn.referent())) {
                continue;
            }
            return turn.resolvedQuestion().trim();
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            ConversationTurn turn = history.get(i);
            if (!blank(turn.resolvedQuestion())) {
                return turn.resolvedQuestion().trim();
            }
        }
        return null;
    }

    private static boolean containsAny(String text, Set<String> cues) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        for (String cue : cues) {
            if (text.contains(cue)) {
                return true;
            }
        }
        return false;
    }

    private static String stripTrailingAsk(String text) {
        return text == null ? "" : text.trim().replaceAll("[？?。.!！]+$", "");
    }

    private static String ensureQuestionMark(String text) {
        String trimmed = text == null ? "" : text.trim();
        if (trimmed.isEmpty()) {
            return trimmed;
        }
        if (trimmed.endsWith("？") || trimmed.endsWith("?")) {
            return trimmed;
        }
        // Prefer ? for English standalone questions.
        if (mostlyLatin(trimmed)) {
            return trimmed + "?";
        }
        return trimmed + "？";
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    /**
     * A constraint edit replaces a slot instead of gluing the new sentence onto the
     * whole previous question. Plain additions such as 「再加上过滤条件」stay on the glue path.
     */
    static String rewriteConstraintEdit(String followUp, List<ConversationTurn> history) {
        if (followUp == null || history == null || history.isEmpty()) {
            return null;
        }
        String text = followUp.trim();
        String corrected = rewriteCountryCorrection(text, history);
        if (corrected != null) {
            return corrected;
        }
        String sales = rewriteSalesComparison(text, history);
        if (sales != null) {
            return sales;
        }
        String dropped = rewriteDroppedCondition(text, history);
        if (dropped != null) {
            return dropped;
        }
        return rewriteCityNarrow(text, history);
    }

    private static final Pattern CITY_NARROW = Pattern.compile(
            "^(?:只看|只要)?住在([\\p{IsHan}]{2,12})的?$");

    private static String rewriteCountryCorrection(String text, List<ConversationTurn> history) {
        Matcher matcher = Pattern.compile("(?:说错了|不对|不是)[，,：:\\s]*是([\\p{IsHan}]{2,8})").matcher(text);
        if (!matcher.find()) {
            return null;
        }
        String country = matcher.group(1);
        if (countryMention(country) == null) {
            return null;
        }
        String previous = lastSqlQuestion(history);
        if (previous == null) {
            return null;
        }
        String prior = countryMention(previous);
        if (prior == null || prior.equals(country)) {
            return null;
        }
        return ensureQuestionMark(previous.replace(prior, country));
    }

    private static String rewriteSalesComparison(String text, List<ConversationTurn> history) {
        if (!text.contains("再加上") || !text.contains("销售额")) {
            return null;
        }
        if (!text.contains("比较") && !text.contains("两国")) {
            return null;
        }
        String added = countryMention(text);
        String prior = lastCountry(history);
        if (added == null || prior == null || added.equals(prior)) {
            return null;
        }
        return "比较" + prior + "和" + added + "的发票总销售额，按账单国家名称排序。";
    }

    private static String rewriteDroppedCondition(String text, List<ConversationTurn> history) {
        Matcher matcher = Pattern.compile("去掉\\s*([^，,。]{1,24}?)\\s*条件").matcher(text);
        if (!matcher.find()) {
            return null;
        }
        String target = matcher.group(1).trim();
        String previous = lastSqlQuestion(history);
        if (previous == null || target.isEmpty() || !previous.contains(target)) {
            return null;
        }
        String cleaned = previous.replaceAll(
                "(?:且|和|、|由)?\\s*" + Pattern.quote(target) + "(?:\\s+[A-Za-z]+)?\\s*支持",
                "");
        cleaned = cleaned.replaceAll("且(?=的)", "").replaceAll("\\s{2,}", " ").trim();
        cleaned = cleaned.replaceAll("^[，,、]+|[，,、]+$", "");
        if (cleaned.isBlank() || cleaned.contains(target) || cleaned.equals(previous)) {
            return null;
        }
        if (text.contains("姓氏") && !cleaned.contains("按姓氏")) {
            cleaned = stripTrailingAsk(cleaned) + "，按姓氏排序";
        }
        return ensureQuestionMark(cleaned);
    }

    private static String rewriteCityNarrow(String text, List<ConversationTurn> history) {
        String core = text.trim().replaceAll("[？?。.!！]+$", "");
        Matcher matcher = CITY_NARROW.matcher(core);
        if (!matcher.find()) {
            return null;
        }
        String previous = lastSqlQuestion(history);
        if (previous == null || !previous.contains("客户")) {
            return null;
        }
        if (!previous.contains("多少") && !previous.contains("支持")) {
            return null;
        }
        String country = countryMention(previous);
        if (country == null) {
            country = lastCountry(history);
        }
        if (country == null) {
            return null;
        }
        return country + "住在" + matcher.group(1) + "的客户有多少位？";
    }

    static boolean addsFilter(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String core = text.trim();
        return core.contains("再加上")
                || core.contains("追加过滤")
                || core.contains("再加一个条件")
                || core.contains("只看")
                || core.contains("只要")
                || core.contains("住在")
                || core.startsWith("其中")
                || core.contains("去掉")
                || core.contains("不要城市")
                || core.contains("按姓氏");
    }

    /**
     * Short replies that only fill a missing slot (「我指德国」) rather than start a new question.
     */
    public static boolean looksLikeSlotFill(String question) {
        if (question == null || question.isBlank()) {
            return false;
        }
        String core = question.trim().replaceAll("[？?。.!！]+$", "");
        if (core.isEmpty() || core.length() > 24) {
            return false;
        }
        if (core.startsWith("我指") || core.startsWith("是指") || core.startsWith("指的是")
                || core.startsWith("国家是") || core.startsWith("对象是")) {
            return true;
        }
        if (core.contains("销售额") || core.contains("发票") || core.contains("多少")
                || core.contains("列出") || core.contains("名单") || core.contains("平均")) {
            return false;
        }
        if (isBareName(core)) {
            return true;
        }
        return countryMention(core) != null && core.length() <= 8;
    }

    /** 「Aisha Duo」这种只报一个名字的回答：用于补上一轮澄清里缺的对象。 */
    public static String bareName(String text) {
        if (text == null) {
            return null;
        }
        String core = text.trim().replaceAll("[？?。.!！]+$", "").trim();
        return isBareName(core) ? core : null;
    }

    /** 把补充上来的名字代进上一轮没说清的问句：他有多少张专辑？ + Aisha Duo。 */
    public static String bindName(String question, String name) {
        if (question == null || question.isBlank() || name == null || name.isBlank()) {
            return question;
        }
        String text = bindPhrase(question, PERSON_APPOSITIVE, name.trim());
        text = bindPhrase(text, BAND_APPOSITIVE, name.trim());
        text = bindPronoun(text, HE, name.trim());
        text = bindPronoun(text, SHE, name.trim());
        return text;
    }

    private static boolean isBareName(String text) {
        if (text.length() > 24) {
            return false;
        }
        long latin = text.chars()
                .filter(c -> (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z'))
                .count();
        // 只有「只是一个名字」才算补槽：拉丁字母为主，且不含中文（中文句子走 countryMention 那条）。
        if (latin < 2 || text.chars().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN)) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!(Character.isLetterOrDigit(c) || Character.isWhitespace(c)
                    || c == '\'' || c == '’' || c == '&' || c == '.' || c == '-' || c == '·')) {
                return false;
            }
        }
        return true;
    }

    private static String lastReferent(List<ConversationTurn> history, String kind) {
        for (int i = history.size() - 1; i >= 0; i--) {
            ConversationTurn turn = history.get(i);
            if (kind.equals(turn.referentKind())
                    && turn.referent() != null
                    && !turn.referent().isBlank()) {
                return turn.referent();
            }
        }
        return null;
    }

    private static String lastSqlQuestion(List<ConversationTurn> history) {
        for (int i = history.size() - 1; i >= 0; i--) {
            ConversationTurn turn = history.get(i);
            if (turn.sqlSummary() != null
                    && !turn.sqlSummary().isBlank()
                    && turn.resolvedQuestion() != null
                    && !turn.resolvedQuestion().isBlank()) {
                return turn.resolvedQuestion();
            }
        }
        return null;
    }

    private static String lastAnyReferent(List<ConversationTurn> history) {
        for (int i = history.size() - 1; i >= 0; i--) {
            ConversationTurn turn = history.get(i);
            if (turn.referent() != null && !turn.referent().isBlank()) {
                return turn.referent();
            }
        }
        return null;
    }

    private static String shiftYear(String text, List<ConversationTurn> history) {
        String previous = lastSqlQuestion(history);
        Matcher changeTo = YEAR_REPLACE.matcher(text);
        if (changeTo.find()) {
            String newYear = changeTo.group(1);
            if (previous == null) {
                return null;
            }
            Matcher matcher = YEAR.matcher(previous);
            int start = -1;
            int end = -1;
            while (matcher.find()) {
                start = matcher.start();
                end = matcher.end();
            }
            if (start >= 0) {
                return previous.substring(0, start) + newYear + previous.substring(end);
            }
            return previous + "。" + newYear + "年";
        }
        if (!text.contains("还是去年") && !text.contains("换成今年")) {
            return null;
        }
        if (previous == null) {
            return null;
        }
        Matcher matcher = YEAR.matcher(previous);
        int start = -1;
        int end = -1;
        String yearText = null;
        while (matcher.find()) {
            start = matcher.start();
            end = matcher.end();
            yearText = matcher.group();
        }
        if (yearText == null) {
            return null;
        }
        int year = Integer.parseInt(yearText);
        int shifted = text.contains("换成今年") ? Year.now(SHANGHAI).getValue() : year - 1;
        return previous.substring(0, start) + shifted + previous.substring(end);
    }
}

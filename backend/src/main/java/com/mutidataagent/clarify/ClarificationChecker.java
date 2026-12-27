package com.mutidataagent.clarify;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Asks for a missing metric, time, object, or filter before SQL generation.
 * Document-only questions are left to the normal tool path; cross-source questions
 * split out the SQL sub-question and only check its slots.
 */
public class ClarificationChecker {

    private static final Pattern YEAR = Pattern.compile("(?:19|20)\\d{2}");
    private static final Pattern ONE_INVOICE = Pattern.compile("发票编号\\s*(?:为|是)\\s*\\d+");
    private static final Pattern AMOUNT_BOUND = Pattern.compile(
            "(?:金额|金額)\\s*(?:不低于|不少于|不高于|不超过|大于|超过|高于|小于|低于)\\s*\\d+(?:\\.\\d+)?");
    private static final Pattern DOCUMENT_HOP = Pattern.compile(
            "再根据文档|并根据文档|结合文档|对照文档|文档说明|文档里|文档中|根据文档|知识库|手册");
    private static final List<String> DOCUMENT_CUES = List.of(
            "文档", "手册", "说明书", "蓝牙", "bluetooth", "speaker", "扬声器", "pdf", "知识库",
            "已入库", "《", "ingested",
            "音箱", "包装", "开箱", "滤网", "防尘罩", "毛重", "倒放", "保修",
            "静夜思", "春晓", "葛底斯堡", "宪法", "论语", "泄密", "独立宣言", "麦琪", "表链");
    private static final List<String> GROWTH = List.of("增长率", "同比", "环比", "趋势", "增长了");
    private static final List<String> OBJECTS = List.of(
            "发票明细", "播放列表", "音乐类型", "媒体类型",
            "艺术家", "音乐家", "歌手", "乐队",
            "专辑", "唱片", "唱碟", "作品",
            "歌曲", "曲目", "曲子",
            "客户", "客戶", "顧客", "顾客", "买家",
            "员工", "雇员", "职员", "店员",
            "发票", "發票", "账单", "帳單", "帐单", "销售额", "銷售額",
            "artist", "album", "track", "song", "customer", "employee",
            "invoice", "playlist", "genre", "mediatype");
    private static final Pattern COUNT_MEASURE = Pattern.compile(
            "(?:多少|几|幾)\\s*[位张張首个個条條名人笔筆份家次本种種项項]");
    private static final Pattern NAMED_PARTY = Pattern.compile(
            "(?:客户|顾客|买家|艺术家|音乐家|歌手|乐队|员工|雇员|职员|店员)\\s*"
                    + "([A-Za-z][A-Za-z0-9.'/&-]{1,40})");
    private static final List<String> VAGUE = List.of(
            "哪个最高", "谁最多", "最多的是谁", "平均是多少", "总数是多少", "帮我比较一下", "筛选之后",
            "怎么样", "怎样", "帮我查一下", "相关信息", "分析一下", "总结一下", "什么情况");

    public static String merge(String originalQuestion, String supplement) {
        String supplementText = supplement == null ? "" : supplement.trim();
        if (originalQuestion == null || originalQuestion.isBlank()) {
            return supplementText;
        }
        if (supplementText.isBlank()) {
            return originalQuestion.trim();
        }
        return originalQuestion.trim() + "。" + supplementText;
    }

    public SlotCheck check(String question) {
        return check(question, null);
    }

    public SlotCheck check(String question, String catalog) {
        String text = question == null ? "" : question.trim();
        if (text.isEmpty() || com.mutidataagent.ask.FollowUpResolver.asksToTranslatePrevious(text)
                || historicalPopulation(text)) {
            return new SlotCheck(Map.of(), List.of(), null);
        }
        // 只对 SQL 子问题检查槽位；纯文档问题或文档子问题不阻塞（整改方案 §5.5）。
        String sqlSub = sqlSubQuestion(text);
        if (sqlSub == null || sqlSub.isBlank()) {
            return new SlotCheck(Map.of(), List.of(), null);
        }
        return checkSql(sqlSub, catalog);
    }

    /**
     * 拆 SQL 子问题与文档子问题：文档跳转标记之前的半段是 SQL 子问题。
     * 纯文档问题（无结构化 SQL 半段）返回 null，不检查槽位。
     */
    private String sqlSubQuestion(String text) {
        Matcher hop = DOCUMENT_HOP.matcher(text);
        if (hop.find()) {
            String prefix = text.substring(0, hop.start()).trim();
            // 「请根据文档……」里的「请」不是查询。没有指标、对象或数量时，整句按文档问题处理。
            if (prefix.isBlank() || !looksLikeSql(prefix)) {
                return null;
            }
            return prefix;
        }
        if (mentionsDocument(text)) {
            return null;
        }
        return text;
    }

    private boolean looksLikeSql(String text) {
        return GROWTH.stream().anyMatch(text::contains)
                || VAGUE.stream().anyMatch(text::contains)
                || firstContained(text, OBJECTS) != null
                || metric(text) != null
                || text.contains("谁")
                || text.contains("多少")
                || text.contains("几")
                || text.contains("统计")
                || text.contains("查询");
    }

    private SlotCheck checkSql(String text, String catalog) {
        if (asksForOperationAudit(text)) {
            return new SlotCheck(
                    Map.of("对象", "数据库操作", "指标", "数量"),
                    List.of("审计数据源"),
                    "当前业务库只保存业务数据现状，不含删除或更新操作的审计历史。"
                            + "请提供或指定数据库审计日志等操作记录；不能从现有行数反推出删除次数。");
        }
        Map<String, String> slots = new LinkedHashMap<>();
        String metric = metric(text);
        if (metric != null) {
            slots.put("指标", metric);
        }
        String object = firstContained(text, OBJECTS);
        if (object != null) {
            slots.put("对象", object);
        }
        // Moisture/doc-QA: any user-named target (not a closed noun list) clears the object need.
        if (object == null && moistureTopic(text) && moistureHasPlausibleTarget(text)) {
            slots.put("对象", "已补充");
            object = "已补充";
        }
        Matcher year = YEAR.matcher(text);
        if (year.find()) {
            slots.put("时间", year.group());
        }
        if (hasFilter(text)) {
            slots.put("过滤条件", "已给出");
        }

        List<String> missing = new ArrayList<>();
        boolean growth = GROWTH.stream().anyMatch(text::contains);
        if (growth && !slots.containsKey("时间")) {
            missing.add("时间");
        }
        if ((growth || VAGUE.stream().anyMatch(text::contains) || underspecified(text, slots) || moistureNeedsObject(text))
                && object == null && !missing.contains("对象")) {
            missing.add("对象");
        }
        if (text.contains("筛选") && !slots.containsKey("过滤条件")) {
            missing.add("过滤条件");
        }
        if (slots.containsKey("对象") && metric == null && !hasRequest(text) && !namesRelation(text)
                && !moistureTopic(text)
                && !"销售额".equals(slots.get("对象"))) {
            missing.add("指标");
        }
        if (object == null && metric != null && !missing.contains("对象")
                && ("平均".equals(metric) || text.contains("平均值") || text.contains("均值"))) {
            missing.add("对象");
        }
        if (object == null && metric == null && text.contains("统计一下") && !moistureTopic(text)) {
            if (!missing.contains("指标")) {
                missing.add("指标");
            }
            if (!missing.contains("对象")) {
                missing.add("对象");
            }
        }
        if (ambiguousPerson(text, catalog) && !missing.contains("对象")) {
            missing.add("对象");
        }
        if (danglingPronoun(text) && !missing.contains("对象")) {
            // 「他有多少张专辑」有对象（专辑）但没有任何可绑定的人，仍属缺对象。
            missing.add("对象");
        }
        if (unboundPluralOrDemonstrativePerson(text) && !missing.contains("对象")) {
            missing.add("对象");
        }
        if (com.mutidataagent.ask.FollowUpResolver.danglingUnboundCountry(text)
                && !missing.contains("过滤条件")) {
            missing.add("过滤条件");
        }
        if (danglingTheseEntities(text) && !missing.contains("过滤条件")) {
            missing.add("过滤条件");
        }
        if (ambiguousAmount(text)) {
            missing.add("口径");
        }
        // Growth with entity+time but no measure words: nudge 销售额/数量 without a closed domain list.
        if (growth
                && slots.containsKey("时间")
                && slots.containsKey("对象")
                && !hasGrowthMeasure(text)
                && !missing.contains("口径")
                && !"销售额".equals(slots.get("对象"))
                && !"发票".equals(slots.get("对象"))
                && !slots.getOrDefault("对象", "").contains("额")) {
            missing.add("口径");
        }
        if (missing.isEmpty()) {
            return new SlotCheck(slots, List.of(), null);
        }
        return new SlotCheck(slots, List.copyOf(missing), questionFor(text, missing, slots));
    }

    /**
     * 用户拒绝补充：列出仍缺槽位与停止原因，不做业务假设（整改方案 §5.5）。
     */
    public String refusalMessage(SlotCheck check) {
        List<String> missing = check == null || check.missing() == null ? List.of() : check.missing();
        if (missing.isEmpty()) {
            return "你拒绝补充。查询已停止，不再查询，不会替你假设业务指标或口径。";
        }
        return "你拒绝补充，仍缺少：" + String.join("、", missing)
                + "。查询已停止，不再查询，不会替你假设业务指标或口径。";
    }

    /** Final remind copy: still name missing slots and keep examples — never only「停止」. */
    public String finalRemindQuestion(SlotCheck check) {
        if (check == null || !check.needsClarification()) {
            return "还差关键信息才能继续查询。请补充对象、时间或指标口径（如销售额、数量）后再试。";
        }
        String body = check.clarificationQuestion();
        if (body == null || body.isBlank()) {
            return "还差关键信息才能继续查询：请补充" + String.join("、", check.missing()) + "。";
        }
        if (body.startsWith("还差关键信息")) {
            return body.contains("不再查询") ? body : "不再查询。" + body;
        }
        return "还差关键信息，不再查询。" + body;
    }

    public boolean asksCount(String question) {
        String text = question == null ? "" : question;
        return text.contains("多少")
                || text.contains("数量")
                || text.contains("总数")
                || text.contains("總數")
                || text.contains("次数")
                || text.contains("一共")
                || text.contains("共有")
                || COUNT_MEASURE.matcher(text).find()
                || text.toLowerCase(java.util.Locale.ROOT).contains("how many");
    }

    public boolean refuses(String supplement) {
        if (supplement == null || supplement.isBlank()) {
            return false;
        }
        return supplement.contains("不补充")
                || supplement.contains("拒绝补充")
                || supplement.contains("别问了")
                || supplement.contains("不知道");
    }

    private boolean historicalPopulation(String text) {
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

    private boolean ambiguousPerson(String text, String catalog) {
        if (text != null && text.contains("人员")
                && catalog != null && "adventureworks".equalsIgnoreCase(catalog.trim())) {
            return false;
        }
        return ambiguousPerson(text);
    }

    private boolean ambiguousPerson(String text) {
        boolean asksPeople = text.contains("多少人") || text.contains("人数") || text.contains("人员");
        if (!asksPeople) {
            return false;
        }
        return !text.contains("客户") && !text.contains("员工") && !text.contains("艺术家");
    }

    private boolean ambiguousAmount(String text) {
        String folded = text.toLowerCase(java.util.Locale.ROOT);
        if (!containsAny(folded, "金额", "金額", "amount")) {
            return false;
        }
        if (hasExplicitCaliber(folded)) {
            return false;
        }
        if (identifiesOneInvoice(folded)) {
            return false;
        }
        if (amountIsCountFilter(folded)) {
            return false;
        }
        return !(hasAmountAggregation(folded) && hasAmountScope(folded));
    }

    private boolean identifiesOneInvoice(String text) {
        return ONE_INVOICE.matcher(text).find();
    }

    private boolean amountIsCountFilter(String text) {
        return COUNT_MEASURE.matcher(text).find() && AMOUNT_BOUND.matcher(text).find();
    }

    private boolean hasExplicitCaliber(String text) {
        return containsAny(text,
                "总额", "总金额", "總額", "總金額",
                "单价", "單價",
                "销售额", "銷售額", "销售金额", "銷售金額",
                "消费额", "消費額", "消费金额", "消費金額",
                "total amount", "unit price");
    }

    private boolean hasAmountAggregation(String text) {
        return containsAny(text, "平均", "均值", "合计", "总计", "总和", "最高", "最低", "average", "avg");
    }

    private boolean hasAmountScope(String text) {
        return containsAny(text,
                "每张", "每張", "每位", "每个", "每個", "每首",
                "发票", "發票", "账单", "帳單", "帐单",
                "客户", "客戶", "歌曲",
                "invoice", "customer", "track", "per ", "bill");
    }

    private boolean containsAny(String text, String... parts) {
        for (String part : parts) {
            if (text.contains(part)) {
                return true;
            }
        }
        return false;
    }

    private boolean underspecified(String text, Map<String, String> slots) {
        if (text.contains("统计") || text.contains("查询")) {
            return false;
        }
        // 「Aisha Duo他是谁」：名字已给出对象，只是句子短，不算缺对象。
        if (com.mutidataagent.ask.FollowUpResolver.namesLatinSubject(text)) {
            return false;
        }
        return text.length() <= 12
                && !slots.containsKey("时间")
                && !slots.containsKey("过滤条件")
                && metric(text) == null;
    }

    private boolean namesRelation(String text) {
        return text.contains("上级") || text.contains("上司") || text.contains("下属")
                || text.contains("下级") || text.contains("经理") || text.contains("汇报");
    }

    private boolean hasRequest(String text) {
        return text.contains("谁") || text.contains("哪") || text.contains("什么")
                || text.contains("列出") || text.contains("名称") || text.contains("叫")
                || text.contains("名单") || text.contains("列表") || text.contains("排序");
    }

    /** A book, picture, or manual question should not be remapped onto a database column. */
    public boolean mentionsIngestedDocument(String text) {
        return text != null && mentionsDocument(text);
    }

    /**
     * Document-only questions go straight to retrieval.
     * A question that also asks for a database figure stays on the tool path.
     */
    public boolean isDocumentOnly(String text) {
        if (text == null || text.isBlank() || !mentionsDocument(text)) {
            return false;
        }
        if (text.contains("数据库") || text.contains("同时查询") || text.contains("并查询")) {
            return false;
        }
        return sqlSubQuestion(text) == null;
    }

    private boolean mentionsDocument(String text) {
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        return DOCUMENT_CUES.stream().anyMatch(lower::contains);
    }

    private boolean asksForOperationAudit(String text) {
        boolean operation = text.contains("删除操作")
                || text.contains("更新操作")
                || text.toLowerCase(java.util.Locale.ROOT).contains("delete operation")
                || text.toLowerCase(java.util.Locale.ROOT).contains("update operation");
        return operation && asksCount(text);
    }

    private String metric(String text) {
        if (GROWTH.stream().anyMatch(text::contains)) {
            return "增长率";
        }
        if (text.contains("总额") || text.contains("金额") || text.contains("销售额") || text.contains("銷售額")) {
            return "金额";
        }
        if (text.contains("平均")) {
            return "平均";
        }
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        if (text.contains("多少") || text.contains("数量") || text.contains("总数") || text.contains("最多") || text.contains("最少")
                || text.contains("次数") || text.contains("记录数")
                || lower.contains("count") || lower.contains("how many") || lower.contains("number of")
                || COUNT_MEASURE.matcher(text).find()) {
            return "数量";
        }
        if (text.contains("统计") && firstContained(text, OBJECTS) != null) {
            return "数量";
        }
        return null;
    }

    private boolean danglingPronoun(String text) {
        return com.mutidataagent.ask.FollowUpResolver.hasDanglingPersonPronoun(text);
    }

    /**
     * 「他们的账单」「这个人买了多少」有业务词但仍缺可绑定的人/群体。
     * 单轮无上文时必须追问对象，不能默认成全库汇总。
     */
    private boolean unboundPluralOrDemonstrativePerson(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        if (NAMED_PARTY.matcher(text).find()) {
            return false;
        }
        if (com.mutidataagent.ask.FollowUpResolver.countryMention(text) != null) {
            return false;
        }
        if (text.contains("此人")) {
            return true;
        }
        if (text.contains("这个人") || text.contains("那个人")) {
            return com.mutidataagent.ask.FollowUpResolver.hasDanglingPersonAppositive(text);
        }
        return com.mutidataagent.ask.FollowUpResolver.hasPluralPronoun(text);
    }

    private boolean danglingTheseEntities(String text) {
        if (text == null) {
            return false;
        }
        boolean these = text.contains("这些客户") || text.contains("那些客户")
                || text.contains("这些发票") || text.contains("那些发票");
        if (!these) {
            return false;
        }
        return com.mutidataagent.ask.FollowUpResolver.countryMention(text) == null
                && !NAMED_PARTY.matcher(text).find();
    }

    private boolean hasFilter(String text) {
        return text.contains("为") || text.contains("超过") || text.contains("大于") || text.contains("小于")
                || text.contains("包含") || text.contains("开头") || text.contains("名称是") || text.contains("国家是")
                || NAMED_PARTY.matcher(text).find();
    }

    private String firstContained(String text, List<String> candidates) {
        for (String candidate : candidates) {
            if (text.contains(candidate)) {
                return candidate;
            }
        }
        return null;
    }


    private boolean hasGrowthMeasure(String text) {
        return containsAny(text,
                "销售额", "销售金额", "发票总额", "发票总金额", "总金额", "金额",
                "销量", "数量", "张数", "笔数", "条数",
                "专辑数", "歌曲数", "曲目数",
                "revenue", "sales", "quantity", "amount", "total");
    }

    private boolean moistureTopic(String text) {
        return text.contains("防潮") || text.contains("防湿") || text.contains("潮湿") || text.contains("受潮")
                || text.contains("干燥剂") || text.contains("除湿") || text.contains("发霉");
    }

    /**
     * Ask for object only when the moisture question has no user-named target yet.
     * Do not use a closed household-noun whitelist; any invented object should proceed to the AI.
     */
    private boolean moistureNeedsObject(String text) {
        return moistureTopic(text) && !moistureHasPlausibleTarget(text);
    }

    /**
     * Soft structure check: strip seasonal fillers and moisture/ask scaffolding;
     * any remaining CJK/letter content means the user already named a target.
     * Example chips are UX hints only, not an acceptance whitelist.
     */
    private boolean moistureHasPlausibleTarget(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String rest = text;
        String[] fillers = {
                "梅雨季节",
                "梅雨天",
                "梅雨",
                "雨季",
                "回南天",
                "夏天",
                "冬季",
                "潮湿天气",
                "阴雨天",
                "阴雨"
        };
        for (String filler : fillers) {
            rest = rest.replace(filler, "");
        }
        String[] scaffolding = {
                "要放入什么",
                "放入什么",
                "放什么",
                "用什么",
                "怎么办",
                "怎么做",
                "怎么",
                "如何",
                "怎样",
                "是否",
                "要不要",
                "防潮",
                "防湿",
                "受潮",
                "潮湿",
                "干燥剂",
                "除湿剂",
                "除湿",
                "发霉",
                "需要",
                "放入",
                "放点",
                "放些",
                "放置",
                "使用",
                "什么",
                "吗",
                "呢",
                "啊",
                "呀",
                "吧",
                "的",
                "了",
                "么",
                "要",
                "放",
                "？",
                "?",
                "。",
                "！",
                "!",
                "，",
                ",",
                "、",
                "；",
                ";",
                "：",
                ":",
                " ",
                "\t"
        };
        for (String piece : scaffolding) {
            rest = rest.replace(piece, "");
        }
        for (int i = 0; i < rest.length(); i++) {
            char c = rest.charAt(i);
            if (Character.isLetterOrDigit(c) || (c >= '\u4e00' && c <= '\u9fff')) {
                return true;
            }
        }
        return false;
    }

    private String questionFor(String question, List<String> missing, Map<String, String> slots) {
        StringBuilder text = new StringBuilder();
        text.append("这个问题还不完整，我还没法查库/回答。");
        if (!slots.isEmpty()) {
            text.append("我已经认出：");
            boolean first = true;
            for (Map.Entry<String, String> entry : slots.entrySet()) {
                if (!first) {
                    text.append("；");
                }
                first = false;
                text.append(plainRecognized(entry.getKey(), entry.getValue()));
            }
            text.append("。");
        }
        for (String slot : missing) {
            text.append(explainMissing(question, slot));
        }
        List<String> examples = examplesFor(question, missing);
        if (!examples.isEmpty()) {
            text.append("你可以这样补充，例如：");
            text.append(String.join("；", examples));
            text.append("。");
        }
        return text.toString();
    }

    private String plainRecognized(String key, String value) {
        if ("指标".equals(key)) {
            if ("增长率".equals(value)) {
                return "你在问增长率";
            }
            if ("金额".equals(value)) {
                return "你在问金额";
            }
            if ("平均".equals(value)) {
                return "你在问平均值";
            }
            if ("数量".equals(value)) {
                return "你在问数量";
            }
            return "指标是" + value;
        }
        if ("对象".equals(key)) {
            return "对象是" + value;
        }
        if ("时间".equals(key)) {
            return "时间是" + value;
        }
        if ("筛选条件".equals(key)) {
            return "已有筛选条件";
        }
        return key + "是" + value;
    }

    private String explainMissing(String question, String slot) {
        if ("对象".equals(slot)) {
            if (moistureTopic(question)) {
                return "缺『对象』：要防潮的是谁或什么（如衣柜、鞋子、箱子）。例：衣柜里放什么防潮。";
            }
            if (ambiguousPerson(question)) {
                return "缺『对象』：人员要说明是客户、员工还是艺术家。例：有多少位客户。";
            }
            if (GROWTH.stream().anyMatch(question::contains)) {
                return "缺『对象』：要统计增长率的是谁或什么（如销售额、发票总额、艺术家曲目数）。例：2023 年销售额增长率是多少。";
            }
            return "缺『对象』：要统计或查询的是谁或什么（如艺术家、客户、发票）。例：艺术家有多少位。";
        }
        if ("时间".equals(slot)) {
            return "缺『时间』：哪一年或哪段时间。例：2023 年。";
        }
        if ("指标".equals(slot)) {
            return "缺『指标』：要算数量、金额、平均值还是增长率等。例：数量有多少。";
        }
        if ("过滤条件".equals(slot)) {
            return "缺『过滤条件』：按什么条件筛（如国家、金额范围、名称）。例：国家为 Canada。";
        }
                if ("口径".equals(slot)) {
            if (GROWTH.stream().anyMatch(question::contains)) {
                return "缺「口径」：增长率要说明算的是销售额、数量还是其他指标。例如：2024 年销售额增长率是多少？";
            }
            return "缺「口径」：金额要说清是总额、单价还是销售额。例如：发票总额是多少？";
        }
        if ("操作审计源".equals(slot)) {
            return "缺『操作审计源』：需要指定审计日志等操作记录来源。";
        }
        return "缺『" + slot + "』：还请补充这一项。";
    }

    private List<String> examplesFor(String question, List<String> missing) {
        List<String> examples = new ArrayList<>();
        if (missing.contains("对象") && moistureTopic(question)) {
            examples.add("衣柜里放什么防潮");
            examples.add("鞋子怎么防潮");
            examples.add("箱子里放入干燥剂可以吗");
            return examples;
        }
        if (missing.contains("时间") && missing.contains("对象") && GROWTH.stream().anyMatch(question::contains)) {
            examples.add("2023 年销售额增长率是多少");
            examples.add("2013 年相对 2012 年发票总额增长多少");
            return examples;
        }
        if (missing.contains("时间") && GROWTH.stream().anyMatch(question::contains)) {
            examples.add("2023 年");
            examples.add("2013 年相对 2012 年");
        }
        if (missing.contains("对象") && ambiguousPerson(question)) {
            examples.add("有多少位客户");
            examples.add("员工有多少人");
        } else if (missing.contains("对象") && !moistureTopic(question)) {
            if (GROWTH.stream().anyMatch(question::contains)) {
                examples.add("销售额");
                examples.add("发票总额");
            } else {
                examples.add("艺术家有多少位");
                examples.add("客户数量是多少");
            }
        }
        if (missing.contains("指标")) {
            examples.add("数量有多少");
            examples.add("金额是多少");
        }
        if (missing.contains("过滤条件")) {
            examples.add("国家为 Canada");
            examples.add("金额大于 1");
        }
                if (missing.contains("口径")) {
            if (GROWTH.stream().anyMatch(question::contains)) {
                // Short chips: user already may have year/object; click fills supplement only.
                examples.add("销售额");
                examples.add("数量");
                examples.add("发票总额");
            } else {
                examples.add("发票总额是多少");
                examples.add("单价是多少");
            }
        }
        if (examples.size() > 3) {
            return List.copyOf(examples.subList(0, 3));
        }
        return examples;
    }
}

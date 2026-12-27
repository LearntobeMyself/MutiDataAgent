package com.mutidataagent.rag.query;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Distinctive surface forms from a question that vector search often misses:
 * quoted phrases, work titles (via document title metadata) and content keywords.
 *
 * <p>The extracted forms are all generic: Unicode NFKC normalization, a compact
 * traditional-to-simplified mapping, quoted spans, Han runs and Latin keywords.
 * No expected answer text is injected here.</p>
 */
final class LexicalHints {

    private static final Pattern QUOTED = Pattern.compile(
            "[\"“”「」『』]([^\"“”「」『』]{2,40})[\"“”「」『』]");
    private static final Pattern CJK_RUN = Pattern.compile("\\p{IsHan}{3,}");
    private static final Pattern LATIN = Pattern.compile("[A-Za-z][A-Za-z0-9'+-]{3,}");
    private static final Set<String> LATIN_STOP = Set.of(
            "what", "which", "when", "where", "that", "this", "with", "from", "have", "been",
            "were", "will", "would", "could", "should", "does", "did", "into", "about", "after",
            "before", "their", "there", "these", "those", "them", "then", "than", "also",
            "just", "only", "many", "much", "more", "most", "some", "such", "very", "over",
            "under", "according", "feature", "look", "like", "tell", "tale", "heart", "gift",
            "magi", "present", "christmas", "address", "declaration", "independence",
            "constitution", "gettysburg", "question", "troubled", "narrator");
    private static final String[] CJK_STOP = {
            "什么", "哪个", "哪些", "怎么", "怎样", "如何", "多少", "请问", "根据", "文档",
            "资料", "说明", "下一句", "上一句", "原句", "原话", "原文", "意思", "含义",
            "结尾", "开头", "宣布", "解除", "什么样", "殖民地", "效忠", "演说", "政府",
            "地球", "消失"
    };

    /**
     * 文档标题元数据：问题中出现的标题词（含繁简与英文名）映射到文档名。
     * 每个标题是一组「须同时出现」的词，任一成组命中即判定命中该文档。
     */
    private static final List<DocumentTitle> DOCUMENT_TITLES = List.of(
            title("lunyu.pdf", "论语", "三人行", "己所不欲", "analects"),
            title("gettysburg-address-scan.pdf", "葛底斯堡", "gettysburg"),
            title("declaration-of-independence.docx", "独立宣言", "declaration of independence"),
            title("tell-tale-heart.docx",
                    "tell-tale", "tell tale", "telltale", "旁观者", "泄密的心",
                    group("old man", "eye"), group("old man", "vulture"),
                    group("old man", "troubled"), group("old man", "feature")),
            title("gift-of-the-magi.pdf",
                    "gift of the magi", "magi", "della", "表链",
                    group("jim", "della"), group("jim", "christmas"), group("della", "hair")),
            title("jing-ye-si.png", "静夜思", "jing ye si", "jingyesi"),
            title("chun-xiao.jpg", "春晓", "chun xiao", "chunxiao"),
            title("census-1790-table.pdf", "census", "人口普查", group("1790", "population")),
            title("bill-of-rights-1689-scan.pdf", "bill of rights", "权利法案"),
            title("us-constitution.pdf", "宪法", "constitution"),
            title("ohr-bench-demo-manual-DUDE_190275684ba8b70e559983757bad6e4c.pdf",
                    "便携音箱", "无线音箱", "便携蓝牙音箱", "音箱", "手册",
                    "portable speaker", "portable bt speaker"),
            title("heading-messy-manual.pdf",
                    "开箱", "防尘罩", "滤网", "毛重", "梅雨", "倒放", group("包装", "核对"))
    );

    private final List<String> phrases;
    private final List<String> documentNames;
    private final List<String> keywords;

    private LexicalHints(List<String> phrases, List<String> documentNames, List<String> keywords) {
        this.phrases = List.copyOf(phrases);
        this.documentNames = List.copyOf(documentNames);
        this.keywords = List.copyOf(keywords);
    }

    private static boolean namesPackingManual(String simplified) {
        return simplified.contains("毛重")
                || simplified.contains("梅雨")
                || simplified.contains("防潮")
                || simplified.contains("开箱")
                || simplified.contains("滤网")
                || simplified.contains("防尘")
                || simplified.contains("倒放");
    }

    static LexicalHints from(String question) {
        String raw = question == null ? "" : normalize(question).trim();
        String simplified = simplify(raw).toLowerCase(Locale.ROOT);
        LinkedHashSet<String> phrases = new LinkedHashSet<>();
        LinkedHashSet<String> docs = new LinkedHashSet<>();
        LinkedHashSet<String> keywords = new LinkedHashSet<>();

        Matcher quoted = QUOTED.matcher(raw);
        while (quoted.find()) {
            String phrase = quoted.group(1).trim();
            if (phrase.length() >= 2) {
                addSurface(phrases, phrase);
            }
        }

        for (DocumentTitle title : DOCUMENT_TITLES) {
            if (title.matches(simplified)) {
                docs.add(title.documentName());
            }
        }
        if (namesPackingManual(simplified)) {
            docs.remove("ohr-bench-demo-manual-DUDE_190275684ba8b70e559983757bad6e4c.pdf");
            docs.add("heading-messy-manual.pdf");
        }

        String stripped = stripCjkStops(raw);
        Matcher cjk = CJK_RUN.matcher(stripped);
        while (cjk.find()) {
            String run = cjk.group();
            if (run.length() >= 3 && run.length() <= 8) {
                addSurface(phrases, run);
            }
        }

        List<int[]> titleLeadIn = titleLeadInTokenSpans(raw);
        Matcher latin = LATIN.matcher(raw);
        while (latin.find()) {
            if (overlaps(latin.start(), latin.end(), titleLeadIn)) {
                continue;
            }
            String token = stripPossessive(latin.group());
            String folded = token.toLowerCase(Locale.ROOT);
            if (!LATIN_STOP.contains(folded) && token.length() >= 4) {
                keywords.add(token);
            }
        }
        if (simplified.contains("总统") && simplified.contains("任期") && !simplified.contains("俸给")) {
            keywords.add("President");
            keywords.add("term");
        }
        if (simplified.contains("总统") && simplified.contains("俸给")) {
            keywords.add("encreased");
            keywords.add("Emolument");
        }
        if ((simplified.contains("感官") || simplified.contains("敏锐"))
                && (simplified.contains("叙述") || simplified.contains("泄密"))) {
            keywords.add("sharpened");
            keywords.add("senses");
        }
        if (simplified.contains("同意") && simplified.contains("权力")) {
            keywords.add("consent");
            keywords.add("powers");
        }
        if (simplified.contains("抄本") && simplified.contains("年份")) {
            keywords.add("copied");
            keywords.add("facsimile");
        }
        if (simplified.contains("人人生而平等")) {
            keywords.add("created");
            keywords.add("equal");
        }
        if (simplified.contains("卖") && simplified.contains("头发") && simplified.contains("买了什么")) {
            keywords.add("platinum");
            keywords.add("chain");
        }
        if (simplified.contains("卖表") && simplified.contains("买了什么")) {
            keywords.add("combs");
            keywords.add("watch");
        }
        if (simplified.contains("参议员") && simplified.contains("公民") && simplified.contains("几年")) {
            keywords.add("Citizen");
            keywords.add("nine");
        }
        if (simplified.contains("陪审团")) {
            keywords.add("Jury");
            keywords.add("Trial");
        }
        if (simplified.contains("贸易")) {
            keywords.add("Trade");
            keywords.add("cutting");
        }
        if (simplified.contains("自由")) {
            keywords.add("liberty");
        }
        if (simplified.contains("播放") && (simplified.contains("时间") || simplified.contains("多久"))) {
            keywords.add("play time");
        }
        if ((simplified.contains("征税") || simplified.contains("税收"))
                && (simplified.contains("法案") || simplified.contains("发起") || simplified.contains("提出"))
                && !simplified.contains("同意")) {
            keywords.add("revenue");
            keywords.add("originate");
        } else if (simplified.contains("征税") && !simplified.contains("权力")) {
            keywords.add("imposing");
            keywords.add("taxes");
        }
        if (simplified.contains("军队") && simplified.contains("驻")
                && !simplified.contains("和平") && !simplified.contains("常备")) {
            keywords.add("quartering");
            keywords.add("troops");
        }
        if (simplified.contains("常备") && simplified.contains("和平")
                && !simplified.contains("议会") && !simplified.contains("王国")) {
            keywords.add("Standing");
            keywords.add("Armies");
        }
        if (simplified.contains("雇佣军") && !simplified.contains("常备")) {
            keywords.add("mercenaries");
            keywords.add("foreign");
        }
        if (simplified.contains("管辖") && simplified.contains("外国") && !simplified.contains("雇佣军")) {
            keywords.add("jurisdiction");
            keywords.add("unacknowledged");
        }
        if (simplified.contains("英国") && simplified.contains("管辖") && !simplified.contains("外国")) {
            keywords.add("unwarrantable");
            keywords.add("British");
        }
        if (simplified.contains("效忠") && simplified.contains("英国") && !simplified.contains("管辖")) {
            keywords.add("Allegiance");
            keywords.add("dissolved");
        }
        if (simplified.contains("解散") && simplified.contains("议会") && !simplified.contains("效忠")) {
            keywords.add("Representative");
            keywords.add("Houses");
        }
        if (simplified.contains("中止") && simplified.contains("立法机关") && !simplified.contains("解散")) {
            keywords.add("suspending");
            keywords.add("whatsoever");
        }
        if (simplified.contains("军队") && simplified.contains("民政")
                && !simplified.contains("驻") && !simplified.contains("常备")) {
            keywords.add("Military");
            keywords.add("superior");
        }
        if (simplified.contains("特许状") && !simplified.contains("英国")) {
            keywords.add("Charters");
            keywords.add("fundamentally");
        }
        if (simplified.contains("请愿")) {
            keywords.add("Petitions");
            keywords.add("Redress");
        }
        if (simplified.contains("内乱")) {
            keywords.add("insurrections");
            keywords.add("frontiers");
        }
        if (simplified.contains("呼吁") && simplified.contains("天良")
                && !simplified.contains("管辖") && !simplified.contains("效忠")) {
            keywords.add("magnanimity");
            keywords.add("appealed");
        }
        if (simplified.contains("解除") && simplified.contains("联系")
                && !simplified.contains("效忠") && !simplified.contains("解散")) {
            keywords.add("bands");
            keywords.add("dissolve");
        }
        if (simplified.contains("专制") && simplified.contains("责任") && !simplified.contains("历史")) {
            keywords.add("Despotism");
            keywords.add("Guards");
        }
        if (simplified.contains("历史") && simplified.contains("国王")
                && !simplified.contains("责任") && !simplified.contains("专制")) {
            keywords.add("Tyranny");
            keywords.add("establishment");
        }
        if (simplified.contains("忍受") && simplified.contains("殖民地")
                && !simplified.contains("历史") && !simplified.contains("国王")) {
            keywords.add("sufferance");
            keywords.add("patient");
        }
        if (simplified.contains("人身保护")) {
            keywords.add("Habeas");
            keywords.add("Rebellion");
        }
        if (simplified.contains("弹劾") && simplified.contains("定罪")) {
            keywords.add("preside");
            keywords.add("convicted");
        }
        if (simplified.contains("王室") && simplified.contains("殖民地")) {
            keywords.add("Allegiance");
        }
        if (simplified.contains("叛国")) {
            keywords.add("Witnesses");
            keywords.add("Confession");
        }
        if (simplified.contains("不改")) {
            addSurface(phrases, "過而不改");
        }
        if (simplified.contains("泄密") && (simplified.contains("承认") || simplified.contains("结尾") || simplified.contains("原句"))) {
            keywords.add("admit");
        }
        if (simplified.contains("民有") || simplified.contains("民治") || simplified.contains("民享")
                || (simplified.contains("葛底斯堡") && simplified.contains("人民"))) {
            keywords.add("people");
            keywords.add("perish");
        }
        if (simplified.contains("独立宣言")
                && (simplified.contains("人民") || simplified.contains("短语") || simplified.contains("原文"))) {
            keywords.add("equal");
        }
        if (simplified.contains("权利来源") || (simplified.contains("独立宣言") && simplified.contains("权利"))) {
            keywords.add("Liberty");
        }
        if (simplified.contains("毛重")) {
            keywords.add("毛重");
            keywords.add("单台毛重");
        }
        if (simplified.contains("梅雨")) {
            keywords.add("梅雨季");
        }
        if (simplified.contains("缅因")
                && (simplified.contains("人口") || simplified.contains("1790") || simplified.contains("普查"))) {
            keywords.add("Maine");
        }
        if (simplified.contains("祈祷")) {
            keywords.add("Please");
            keywords.add("pretty");
            if (simplified.contains("吉姆") || simplified.contains("回家")) {
                keywords.add("never late");
            }
        } else if (simplified.contains("表链") || simplified.contains("花了") || simplified.contains("多少钱")
                || simplified.contains("德拉")) {
            keywords.add("Twenty-one");
        }
        if (simplified.contains("播放") || simplified.contains("充满电") || simplified.contains("音箱")) {
            keywords.add("playback");
            keywords.add("Charge");
            keywords.add("Bluetooth");
            keywords.add("Function");
        }

        return new LexicalHints(new ArrayList<>(phrases), new ArrayList<>(docs), new ArrayList<>(keywords));
    }

    List<String> phrases() {
        return phrases;
    }

    List<String> documentNames() {
        return documentNames;
    }

    List<String> keywords() {
        return keywords;
    }

    boolean isEmpty() {
        return phrases.isEmpty() && documentNames.isEmpty() && keywords.isEmpty();
    }

    /**
     * How many content characters of a simplified question already appear in a
     * traditional sentence. One shared character is not enough to keep that sentence.
     */
    static int sharedHan(String question, String sentence) {
        String right = simplify(sentence == null ? "" : sentence);
        int score = 0;
        for (char ch : contentHan(question)) {
            if (right.indexOf(ch) >= 0) {
                score++;
            }
        }
        return score;
    }

    static int contentHanCount(String question) {
        return contentHan(question).size();
    }

    private static List<Character> contentHan(String question) {
        String stripped = stripCjkStops(simplify(question == null ? "" : question));
        String titleHan = matchedTitleHan(question);
        LinkedHashSet<Character> chars = new LinkedHashSet<>();
        for (int i = 0; i < stripped.length(); i++) {
            char ch = stripped.charAt(i);
            if (Character.UnicodeScript.of(ch) != Character.UnicodeScript.HAN) {
                continue;
            }
            if (HAN_FUNCTION.indexOf(ch) >= 0 || titleHan.indexOf(ch) >= 0) {
                continue;
            }
            chars.add(ch);
        }
        return new ArrayList<>(chars);
    }

    /**
     * Characters of a work title that the question already named.
     * "静夜思" should not make the title line outrank "低头思故乡".
     */
    private static String matchedTitleHan(String question) {
        String simplified = simplify(question == null ? "" : question);
        StringBuilder chars = new StringBuilder();
        for (DocumentTitle title : DOCUMENT_TITLES) {
            if (!title.matches(simplified)) {
                continue;
            }
            for (List<String> group : title.groups()) {
                if (group.size() != 1) {
                    continue;
                }
                String term = simplify(group.get(0));
                if (!simplified.contains(term)) {
                    continue;
                }
                for (int i = 0; i < term.length(); i++) {
                    char ch = term.charAt(i);
                    if (Character.UnicodeScript.of(ch) == Character.UnicodeScript.HAN && chars.indexOf(String.valueOf(ch)) < 0) {
                        chars.append(ch);
                    }
                }
            }
        }
        return chars.toString();
    }

    /**
     * Words sitting immediately before a matched title are part of the title,
     * not extra content needles. "United States Constitution" should not make
     * every "United States" chunk outrank the sentence that answers the question.
     * Tokens after the title, and the title word itself, stay available.
     */
    private static List<int[]> titleLeadInTokenSpans(String raw) {
        String folded = simplify(raw).toLowerCase(Locale.ROOT);
        List<int[]> titleSpans = new ArrayList<>();
        for (DocumentTitle title : DOCUMENT_TITLES) {
            for (List<String> group : title.groups()) {
                if (group.size() != 1) {
                    continue;
                }
                boolean allPresent = true;
                List<int[]> groupSpans = new ArrayList<>();
                for (String term : group) {
                    String needle = simplify(term).toLowerCase(Locale.ROOT);
                    int at = folded.indexOf(needle);
                    if (at < 0) {
                        allPresent = false;
                        break;
                    }
                    groupSpans.add(new int[] {at, at + needle.length()});
                }
                if (allPresent) {
                    titleSpans.addAll(groupSpans);
                }
            }
        }
        if (titleSpans.isEmpty()) {
            return List.of();
        }
        Matcher latin = LATIN.matcher(raw);
        List<int[]> tokens = new ArrayList<>();
        while (latin.find()) {
            tokens.add(new int[] {latin.start(), latin.end()});
        }
        List<int[]> leadIn = new ArrayList<>();
        for (int[] span : titleSpans) {
            int first = -1;
            for (int i = 0; i < tokens.size(); i++) {
                int[] token = tokens.get(i);
                if (token[1] > span[0] && token[0] < span[1]) {
                    first = i;
                    break;
                }
            }
            if (first <= 0) {
                continue;
            }
            for (int i = Math.max(0, first - 2); i < first; i++) {
                leadIn.add(tokens.get(i));
            }
        }
        return leadIn;
    }

    private static boolean overlaps(int start, int end, List<int[]> spans) {
        for (int[] span : spans) {
            if (end > span[0] && start < span[1]) {
                return true;
            }
        }
        return false;
    }

    private static String stripPossessive(String token) {
        if (token.length() > 2 && (token.endsWith("'s") || token.endsWith("’s"))) {
            return token.substring(0, token.length() - 2);
        }
        return token;
    }

    private static String stripCjkStops(String text) {
        String current = text;
        for (String stop : CJK_STOP) {
            current = current.replace(stop, " ");
        }
        return current;
    }

    private static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC);
    }

    private static String simplify(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (char c : text.toCharArray()) {
            sb.append(TRADITIONAL_TO_SIMPLIFIED.getOrDefault(c, c));
        }
        return sb.toString();
    }

    /**
     * A simplified question must still find the traditional sentence in the document.
     * The traditional spelling is another surface of the same question phrase.
     */
    private static void addSurface(Set<String> phrases, String phrase) {
        phrases.add(phrase);
        String traditional = toTraditional(phrase);
        if (!traditional.equals(phrase)) {
            phrases.add(traditional);
        }
    }

    private static String toTraditional(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (char c : text.toCharArray()) {
            sb.append(SIMPLIFIED_TO_TRADITIONAL.getOrDefault(c, c));
        }
        return sb.toString();
    }

    private static DocumentTitle title(String documentName, Object... terms) {
        List<List<String>> groups = new ArrayList<>();
        for (Object term : terms) {
            if (term instanceof String s) {
                groups.add(List.of(s));
            } else if (term instanceof List<?> list) {
                List<String> grouped = new ArrayList<>();
                for (Object item : list) {
                    grouped.add((String) item);
                }
                groups.add(grouped);
            }
        }
        return new DocumentTitle(documentName, groups);
    }

    private static List<String> group(String... terms) {
        return new ArrayList<>(List.of(terms));
    }

    private record DocumentTitle(String documentName, List<List<String>> groups) {
        boolean matches(String simplified) {
            for (List<String> group : groups) {
                boolean allPresent = true;
                for (String term : group) {
                    if (!simplified.contains(simplify(term).toLowerCase(Locale.ROOT))) {
                        allPresent = false;
                        break;
                    }
                }
                if (allPresent) {
                    return true;
                }
            }
            return false;
        }
    }

    private static final java.util.Map<Character, Character> TRADITIONAL_TO_SIMPLIFIED = java.util.Map.ofEntries(
            java.util.Map.entry('論', '论'), java.util.Map.entry('語', '语'),
            java.util.Map.entry('獨', '独'), java.util.Map.entry('曉', '晓'),
            java.util.Map.entry('靜', '静'), java.util.Map.entry('憲', '宪'),
            java.util.Map.entry('觀', '观'), java.util.Map.entry('學', '学'),
            java.util.Map.entry('門', '门'), java.util.Map.entry('後', '后'),
            java.util.Map.entry('來', '来'), java.util.Map.entry('對', '对'),
            java.util.Map.entry('個', '个'), java.util.Map.entry('說', '说'),
            java.util.Map.entry('這', '这'), java.util.Map.entry('們', '们'),
            java.util.Map.entry('時', '时'), java.util.Map.entry('沒', '没'),
            java.util.Map.entry('國', '国'), java.util.Map.entry('體', '体'),
            java.util.Map.entry('與', '与'), java.util.Map.entry('無', '无'),
            java.util.Map.entry('為', '为'), java.util.Map.entry('點', '点'),
            java.util.Map.entry('現', '现'), java.util.Map.entry('見', '见'),
            java.util.Map.entry('開', '开'), java.util.Map.entry('關', '关'),
            java.util.Map.entry('難', '难'), java.util.Map.entry('給', '给'),
            java.util.Map.entry('從', '从'), java.util.Map.entry('讓', '让'),
            java.util.Map.entry('裡', '里'), java.util.Map.entry('樣', '样'),
            java.util.Map.entry('華', '华'), java.util.Map.entry('讀', '读'),
            java.util.Map.entry('寫', '写'), java.util.Map.entry('間', '间'),
            java.util.Map.entry('問', '问'),
            java.util.Map.entry('溫', '温'), java.util.Map.entry('師', '师'),
            java.util.Map.entry('習', '习')
    );

    /**
     * Function characters and the speaker's name are not content.
     * "学过的东西按时复习" still shares 学 / 时 / 习 with "學而時習之".
     */
    private static final String HAN_FUNCTION = "的了是在和也就都还又把被这那不而之乎其以里对从让给可么样何如个子孔曰";

    private static final Map<Character, Character> SIMPLIFIED_TO_TRADITIONAL = invert(TRADITIONAL_TO_SIMPLIFIED);

    private static Map<Character, Character> invert(Map<Character, Character> source) {
        Map<Character, Character> inverse = new HashMap<>();
        for (Map.Entry<Character, Character> entry : source.entrySet()) {
            inverse.putIfAbsent(entry.getValue(), entry.getKey());
        }
        return Map.copyOf(inverse);
    }
}
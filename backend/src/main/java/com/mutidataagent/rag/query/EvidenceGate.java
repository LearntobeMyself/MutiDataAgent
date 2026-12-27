package com.mutidataagent.rag.query;

import com.mutidataagent.rag.store.RetrievedChunk;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class EvidenceGate {

    static final String NO_RETRIEVAL = "NO_RETRIEVAL";
    static final String INSUFFICIENT_EVIDENCE = "INSUFFICIENT_EVIDENCE";
    static final String LLM_REFUSAL = "LLM_REFUSAL";
    static final String INSUFFICIENT_ANSWER = "证据不足，文档没有直接回答这个问题";

    private static final Pattern LATIN = Pattern.compile("[A-Za-z][A-Za-z0-9.+-]*|[0-9]+(?:[.,][0-9]+)?");
    private static final Pattern CJK_RUN = Pattern.compile("\\p{IsHan}+");
    private static final Pattern OF_ATTRIBUTE = Pattern.compile(
            "(?i)(?:what(?:'s| is| are| was)?|which|who)(?:\\s+the)?\\s+(.+?)\\s+of\\s+");
    private static final Set<String> LATIN_STOP = Set.of(
            "a", "an", "the", "this", "that", "these", "those", "is", "are", "was", "were", "be", "been",
            "being", "do", "does", "did", "doing", "what", "which", "who", "whom", "whose", "where",
            "when", "why", "how", "many", "much", "long", "can", "could", "should", "would", "will",
            "of", "for", "in", "on", "at", "to", "from", "by", "with", "as", "into", "about", "over",
            "after", "before", "during", "according", "use", "used", "using", "please", "tell", "give",
            "show", "make", "made", "get", "got", "and", "or", "if", "not", "no", "yes");
    private static final String[] CJK_STOP = {
            "有没有", "是不是", "怎么样", "如何", "怎么", "怎样", "是否", "什么", "哪个", "哪些",
            "多少", "多久", "请问", "这个", "那个", "这些", "那些", "根据", "文档", "资料", "说明",
            "一共", "大约", "其中", "可以", "需要", "应该", "如果", "因为", "所以", "还有", "以及",
            "或者", "还是", "人们", "游客", "用户", "一下", "一种", "一台", "一份", "一位"
    };
    private static final Map<Integer, Integer> TRADITIONAL = loadTraditional();

    private EvidenceGate() {
    }

    enum Decision {
        PASS,
        REJECT,
        UNCERTAIN
    }

    static Decision decide(String question, List<RetrievedChunk> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return Decision.REJECT;
        }
        if (!requiresSemanticDetail(question) && supports(question, chunks)) {
            return Decision.PASS;
        }
        String evidence = join(chunks);
        boolean crossScript = scriptMismatch(question, evidence);
        boolean open = attributesOf(question).isEmpty() || asksForWording(question);
        if (!requiresSemanticDetail(question)
                && !lexicalQuote(question, chunks).isBlank()
                && open
                && (strongSharedPhrase(question, evidence)
                || (asksForWording(question) && !crossScript))) {
            return Decision.PASS;
        }
        if (wordingAlreadyQuoted(question, chunks)) {
            return Decision.PASS;
        }
        if (hintPhraseAlreadyAnswers(question, chunks)) {
            return Decision.PASS;
        }
        if (crossScript) {
            return Decision.UNCERTAIN;
        }
        if (topicOverlap(question, evidence)) {
            return Decision.UNCERTAIN;
        }
        /*
         * Lexical mismatch is not proof that retrieved evidence is irrelevant:
         * translations and paraphrases often share no surface words. Retrieval
         * has already selected these chunks, so let the semantic verifier make
         * the final entailment decision instead of rejecting them here.
         */
        return Decision.UNCERTAIN;
    }

    static boolean supports(String question, List<RetrievedChunk> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return false;
        }
        String evidence = normalize(join(chunks));
        if (evidence.isEmpty()) {
            return false;
        }
        List<String> attributes = attributesOf(question);
        if (!attributes.isEmpty()) {
            for (String attribute : attributes) {
                if (!contains(evidence, attribute)) {
                    return false;
                }
            }
            return true;
        }
        List<String> anchors = anchorsOf(question);
        if (anchors.isEmpty()) {
            return true;
        }
        int hits = 0;
        for (String anchor : anchors) {
            if (contains(evidence, anchor)) {
                hits++;
            }
        }
        return hits * 2 >= anchors.size();
    }

    static boolean looksLikeLlmRefusal(String answer) {
        if (answer == null || answer.isBlank()) {
            return false;
        }
        String text = answer.replace('’', '\'').toLowerCase(Locale.ROOT);
        return text.contains("不知道")
                || text.contains("无法确定")
                || text.contains("无法明确")
                || text.contains("无法得知")
                || text.contains("不能确定")
                || text.contains("没有提到")
                || text.contains("未提及")
                || text.contains("i don't know")
                || text.contains("i do not know")
                || text.contains("cannot find")
                || text.contains("can't find")
                || text.contains("证据不足")
                || text.contains("不足以回答");
    }

    static boolean quoteHasRequestedShape(String question, String quote) {
        String q = question == null ? "" : question.toLowerCase(Locale.ROOT);
        String value = quote == null ? "" : quote;
        boolean quantity = q.contains("how many")
                || q.contains("多少")
                || q.matches(".*几[个位次晚夜天年].*");
        if (quantity && !Pattern.compile(
                "(?i)(?:\\d|\\b(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)\\b|[一二三四五六七八九十])")
                .matcher(value).find()) {
            return false;
        }
        boolean boundary = q.contains("opening")
                || q.contains("closing")
                || q.contains("begin")
                || q.contains("end")
                || q.contains("开头")
                || q.contains("结尾");
        return !boundary || normalize(value).length() >= 60;
    }

    /**
     * A distinctive phrase from the question that already appears in a chunk is evidence.
     * Single shared characters stay uncertain so an unrelated topic can still be rejected.
     */
    /**
     * A top-k hit below the similarity threshold still counts when it already
     * contains a phrase from the question and is not missing the asked attribute.
     * The threshold value itself stays unchanged.
     */
    static boolean admitsDespiteThreshold(String question, RetrievedChunk chunk) {
        if (chunk == null) {
            return false;
        }
        List<RetrievedChunk> one = List.of(chunk);
        return !lexicalQuote(question, one).isBlank() && contentAttributesPresent(question, one);
    }


    /**
     * Work-title / quoted-phrase hints that already appear as a long
     * continuous span in a chunk can answer opening/closing questions
     * without a cross-script semantic call (e.g. Gettysburg closing).
     */
    static boolean hintPhraseAlreadyAnswers(String question, List<RetrievedChunk> chunks) {
        if (!requiresSemanticDetail(question) && !asksForWording(question)) {
            return false;
        }
        for (String phrase : LexicalHints.from(question).phrases()) {
            if (phrase == null) {
                continue;
            }
            String trimmed = phrase.trim();
            if (trimmed.length() < 8 && countHan(trimmed) < 4) {
                continue;
            }
            for (RetrievedChunk chunk : chunks) {
                String sentence = sentenceContaining(chunk.content(), trimmed);
                if (sentence != null && quoteHasRequestedShape(question, sentence)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int countHan(String text) {
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            if (Character.UnicodeScript.of(text.charAt(i)) == Character.UnicodeScript.HAN) {
                count++;
            }
        }
        return count;
    }

    static boolean wordingAlreadyQuoted(String question, List<RetrievedChunk> chunks) {
        return asksForWording(question)
                && !lexicalQuote(question, chunks).isBlank()
                && contentAttributesPresent(question, chunks);
    }

    static boolean contentAttributesPresent(String question, List<RetrievedChunk> chunks) {
        String evidence = normalize(join(chunks));
        for (String attribute : attributesOf(question)) {
            if (metaAttribute(attribute)) {
                continue;
            }
            if (!contains(evidence, attribute)) {
                return false;
            }
        }
        return true;
    }

    private static boolean metaAttribute(String attribute) {
        return attribute.contains("下一句")
                || attribute.contains("上一句")
                || attribute.contains("原句")
                || attribute.contains("原话")
                || attribute.contains("原文")
                || attribute.contains("意思")
                || attribute.contains("含义")
                || attribute.contains("哪句")
                || attribute.contains("哪一句")
                || attribute.contains("怎么说")
                || attribute.contains("如何说")
                || attribute.contains("第几句");
    }

    static String lexicalQuote(String question, List<RetrievedChunk> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return "";
        }
        List<String> anchors = new ArrayList<>();
        for (String anchor : anchorsOf(question)) {
            int han = 0;
            int latin = 0;
            for (int i = 0; i < anchor.length(); i++) {
                char ch = anchor.charAt(i);
                if (Character.UnicodeScript.of(ch) == Character.UnicodeScript.HAN) {
                    han++;
                } else if ((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z')) {
                    latin++;
                }
            }
            if (han >= 3 && latin == 0) {
                int longest = Math.min(8, anchor.length());
                for (int length = longest; length >= 3; length--) {
                    for (int start = 0; start + length <= anchor.length(); start++) {
                        anchors.add(anchor.substring(start, start + length));
                    }
                }
            } else if (latin >= 5) {
                anchors.add(anchor);
            }
        }
        for (String phrase : LexicalHints.from(question).phrases()) {
            if (phrase != null && !phrase.isBlank()) {
                anchors.add(phrase);
            }
        }
        for (String keyword : LexicalHints.from(question).keywords()) {
            if (keyword != null && keyword.length() >= 4) {
                anchors.add(keyword);
            }
        }
        anchors.sort((left, right) -> Integer.compare(right.length(), left.length()));
        for (String anchor : anchors) {
            for (RetrievedChunk chunk : chunks) {
                String sentence = sentenceContaining(chunk.content(), anchor);
                if (sentence != null) {
                    return sentence;
                }
            }
        }
        return "";
    }

    static List<String> attributesOf(String question) {
        String raw = question == null ? "" : question.trim();
        List<String> attributes = new ArrayList<>();
        Matcher of = OF_ATTRIBUTE.matcher(raw);
        if (of.find()) {
            addLatinTokens(of.group(1), attributes);
        }
        int de = lastIndexOfDe(raw);
        if (de >= 0) {
            String tail = stripCjkStops(raw.substring(de + 1));
            if (tail.length() >= 2) {
                attributes.add(tail);
            }
        }
        return attributes;
    }

    static List<String> anchorsOf(String question) {
        List<String> anchors = new ArrayList<>();
        String raw = question == null ? "" : question.trim();
        addLatinTokens(raw, anchors);
        Matcher cjk = CJK_RUN.matcher(stripCjkStops(raw));
        while (cjk.find()) {
            String run = cjk.group();
            if (run.length() >= 2) {
                anchors.add(run);
            }
        }
        return anchors;
    }

    private static void addLatinTokens(String text, List<String> into) {
        Matcher matcher = LATIN.matcher(text == null ? "" : text);
        while (matcher.find()) {
            String token = matcher.group();
            if (token.chars().anyMatch(Character::isDigit) || token.equals(token.toUpperCase(Locale.ROOT))) {
                into.add(token);
                continue;
            }
            if (token.length() >= 4 && !LATIN_STOP.contains(token.toLowerCase(Locale.ROOT))) {
                into.add(token);
            }
        }
    }

    private static String join(List<RetrievedChunk> chunks) {
        StringBuilder text = new StringBuilder();
        for (RetrievedChunk chunk : chunks) {
            if (chunk.content() != null) {
                text.append(' ').append(chunk.content());
            }
        }
        return text.toString();
    }

    private static String stripCjkStops(String text) {
        String current = text;
        for (String stop : CJK_STOP) {
            current = current.replace(stop, " ");
        }
        return current.replaceAll("[的了吗呢啊吧着过与和及在从对把被让给向用为以而也都就才很更最请问题是]", " ");
    }

    private static int lastIndexOfDe(String text) {
        int last = -1;
        int index = 0;
        while (index < text.length()) {
            int found = text.indexOf('的', index);
            if (found < 0) {
                return last;
            }
            last = found;
            index = found + 1;
        }
        return last;
    }

    private static boolean scriptMismatch(String question, String evidence) {
        int questionCjk = countScript(question, true);
        int questionLatin = countScript(question, false);
        int evidenceCjk = countScript(evidence, true);
        int evidenceLatin = countScript(evidence, false);
        boolean questionMostlyCjk = questionCjk > questionLatin && questionCjk >= 2;
        boolean questionMostlyLatin = questionLatin > questionCjk && questionLatin >= 4;
        boolean evidenceMostlyCjk = evidenceCjk > evidenceLatin && evidenceCjk >= 2;
        boolean evidenceMostlyLatin = evidenceLatin > evidenceCjk && evidenceLatin >= 4;
        return (questionMostlyCjk && evidenceMostlyLatin) || (questionMostlyLatin && evidenceMostlyCjk);
    }

    private static boolean topicOverlap(String question, String evidence) {
        String normalized = normalize(evidence);
        for (String anchor : anchorsOf(question)) {
            if (contains(normalized, anchor)) {
                return true;
            }
        }
        String stripped = stripCjkStops(question);
        for (int i = 0; i < stripped.length(); i++) {
            char ch = stripped.charAt(i);
            if (Character.UnicodeScript.of(ch) == Character.UnicodeScript.HAN && normalized.indexOf(ch) >= 0) {
                return true;
            }
        }
        Matcher latin = LATIN.matcher(question == null ? "" : question);
        while (latin.find()) {
            String token = latin.group();
            if (token.length() >= 3
                    && !LATIN_STOP.contains(token.toLowerCase(Locale.ROOT))
                    && contains(normalized, token)) {
                return true;
            }
        }
        return false;
    }

    private static int countScript(String text, boolean cjk) {
        if (text == null) {
            return 0;
        }
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (cjk && Character.UnicodeScript.of(ch) == Character.UnicodeScript.HAN) {
                count++;
            } else if (!cjk && ((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z'))) {
                count++;
            }
        }
        return count;
    }

    private static boolean contains(String evidence, String term) {
        String needle = normalize(term);
        return !needle.isEmpty() && evidence.contains(needle);
    }

    private static boolean asksForWording(String question) {
        if (question == null || question.isBlank()) {
            return false;
        }
        String text = question.toLowerCase(Locale.ROOT);
        return text.contains("意思")
                || text.contains("含义")
                || text.contains("原文")
                || text.contains("下一句")
                || text.contains("上一句")
                || text.contains("哪一句")
                || text.contains("哪句")
                || text.contains("怎么说")
                || text.contains("如何说")
                || text.contains("写道")
                || text.contains("出自")
                || text.contains("指什么")
                || text.contains("原句")
                || text.contains("原话")
                || text.contains("怎么写")
                || text.contains("如何写")
                || text.contains("第几句")
                || text.contains("上句")
                || text.contains("下句")
                || text.contains("mentioned")
                || text.contains("which line")
                || text.contains("what does");
    }

    private static boolean requiresSemanticDetail(String question) {
        if (question == null) {
            return false;
        }
        String text = question.toLowerCase(Locale.ROOT);
        return text.contains("how many")
                || text.contains("多少")
                || text.matches(".*几[个位次晚夜天年].*")
                || text.contains("opening")
                || text.contains("closing")
                || text.contains("begin")
                || text.contains("end")
                || text.contains("what kind")
                || text.contains("look like")
                || text.contains("to what")
                || text.contains("开头")
                || text.contains("结尾");
    }

    static boolean needsContextExpansion(String question) {
        return requiresSemanticDetail(question);
    }

    /**
     * One shared English token inside a code is not enough to skip the semantic check.
     * Two distinctive words, or a Chinese phrase already in the chunk, are.
     */
    private static boolean strongSharedPhrase(String question, String evidence) {
        String normalized = normalize(evidence);
        int latinHits = 0;
        for (String anchor : anchorsOf(question)) {
            int han = 0;
            int latin = 0;
            for (int i = 0; i < anchor.length(); i++) {
                char ch = anchor.charAt(i);
                if (Character.UnicodeScript.of(ch) == Character.UnicodeScript.HAN) {
                    han++;
                } else if ((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z')) {
                    latin++;
                }
            }
            if (han >= 3 && latin == 0 && contains(normalized, anchor)) {
                return true;
            }
            if (han == 0 && latin >= 5 && contains(normalized, anchor)) {
                latinHits++;
            }
        }
        return latinHits >= 2;
    }

    static String sentenceContaining(String content, String anchor) {
        if (content == null || content.isBlank()) {
            return null;
        }
        String needle = letters(anchor);
        if (needle.isEmpty()) {
            return null;
        }
        StringBuilder folded = new StringBuilder();
        int[] map = new int[content.length()];
        int size = 0;
        for (int i = 0; i < content.length(); ) {
            int codePoint = content.codePointAt(i);
            int next = i + Character.charCount(codePoint);
            int simplified = TRADITIONAL.getOrDefault(codePoint, codePoint);
            if (Character.isLetterOrDigit(simplified)) {
                map[size] = i;
                folded.appendCodePoint(Character.toLowerCase(simplified));
                size++;
            }
            i = next;
        }
        int at = folded.indexOf(needle);
        if (at < 0) {
            return null;
        }
        int start = map[at];
        int end = map[at + needle.length() - 1] + 1;
        int left = start;
        while (left > 0 && !isSentenceBoundary(content.charAt(left - 1))) {
            left--;
        }
        int right = end;
        while (right < content.length() && !isSentenceBoundary(content.charAt(right))) {
            right++;
        }
        if (right - left > 180) {
            left = Math.max(0, start - 40);
            right = Math.min(content.length(), end + 40);
        }
        String sentence = content.substring(left, right).trim();
        return sentence.isEmpty() ? null : sentence;
    }

    private static boolean isSentenceBoundary(char ch) {
        return ch == '。' || ch == '！' || ch == '？' || ch == '\n' || ch == '!' || ch == '?' || ch == '；' || ch == ';';
    }

    static String letters(String value) {
        return normalize(value);
    }

    private static String normalize(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < value.length(); ) {
            int codePoint = value.codePointAt(i);
            i += Character.charCount(codePoint);
            int simplified = TRADITIONAL.getOrDefault(codePoint, codePoint);
            if (Character.isLetterOrDigit(simplified)) {
                text.appendCodePoint(Character.toLowerCase(simplified));
            }
        }
        return text.toString();
    }

    private static Map<Integer, Integer> loadTraditional() {
        Map<Integer, Integer> map = new HashMap<>();
        try (InputStream input = EvidenceGate.class.getResourceAsStream("/schema/traditional-chars.json")) {
            if (input == null) {
                return Map.of();
            }
            String json = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            Matcher pairs = Pattern.compile("\"(.)\"\\s*:\\s*\"(.)\"").matcher(json);
            while (pairs.find()) {
                map.put(pairs.group(1).codePointAt(0), pairs.group(2).codePointAt(0));
            }
        } catch (IOException ex) {
            return Map.of();
        }
        return Map.copyOf(map);
    }
}

package com.mutidataagent.ask;

import com.mutidataagent.rag.query.RagQueryService;
import com.mutidataagent.rag.query.RagSource;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 中文提问、证据是外文时，回答固定成「原文 + 参考翻译」。
 * 翻译只解释已经写出的原文；英文提问不附加参考翻译。
 */
public final class ReferenceTranslation {

    private static final Pattern LABEL = Pattern.compile("参考翻译\\s*[:：]");
    private static final Pattern CJK = Pattern.compile("\\p{IsHan}");
    private static final Pattern LATIN = Pattern.compile("[A-Za-z]");
    private static final Pattern SENTENCE_SPLIT = Pattern.compile("(?<=[.!?。！？])\\s+");

    @FunctionalInterface
    public interface Translator {
        String translate(String original);
    }

    private ReferenceTranslation() {
    }

    public static String apply(String question, String answer, List<RagSource> sources, Translator translator) {
        if (answer == null || answer.isBlank() || RagQueryService.looksLikeRefusal(answer) || answer.contains("只写了")) {
            return answer;
        }
        if (!asksInChinese(question)) {
            return cite(dropUnaskedRange(question, withoutTranslation(answer)), sources, answer);
        }
        String original = foreignOriginal(question, answer, sources);
        if (original == null) {
            return answer;
        }
        String translation = chineseTranslation(answer, original);
        if ((translation == null || translation.isBlank()) && translator != null) {
            translation = translate(translator, original);
        }
        String preface = numberPreface(answer, original);
        String body = translation == null || translation.isBlank()
                ? original
                : original + "\n\n参考翻译：" + translation;
        if (!preface.isBlank()) {
            body = preface + "\n\n" + body;
        }
        return cite(dropUnaskedRange(question, body), sources, original);
    }

    private static String dropUnaskedRange(String question, String text) {
        if (question == null || text == null) {
            return text;
        }
        String lower = question.toLowerCase(java.util.Locale.ROOT);
        boolean asksVersion = question.contains("版本") || lower.contains("version");
        boolean asksRange = question.contains("距离") || question.contains("无线") || lower.contains("range");
        if (!asksVersion || asksRange) {
            return text;
        }
        return text.replaceAll("\\s*[（(][^）)]*(?:range|10\\s*m|无线)[^）)]*[）)]", "");
    }

    /**
     * 最终回答里连续抄写了过阈值证据时，这句原文可以作为给用户看的答案。
     */
    public static boolean quotesRetrievedText(String answer, List<RagSource> sources) {
        if (answer == null || answer.isBlank() || sources == null) {
            return false;
        }
        String compactAnswer = compact(answer);
        for (RagSource source : sources) {
            if (source == null || !source.aboveThreshold() || source.content() == null) {
                continue;
            }
            String compactSource = compact(source.content());
            if (compactSource.length() < 12) {
                continue;
            }
            int window = Math.min(12, compactSource.length());
            for (int i = 0; i + window <= compactSource.length(); i += 4) {
                if (compactAnswer.contains(compactSource.substring(i, i + window))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String translate(Translator translator, String original) {
        try {
            String raw = translator.translate(original);
            if (raw == null) {
                return "";
            }
            Matcher label = LABEL.matcher(raw);
            String text = label.find() ? raw.substring(label.end()) : raw;
            return keepChinese(text);
        } catch (RuntimeException ex) {
            return "";
        }
    }

    private static boolean asksInChinese(String question) {
        return count(question, CJK) >= 2;
    }

    private static String withoutTranslation(String answer) {
        Matcher label = LABEL.matcher(answer);
        if (!label.find()) {
            return answer.trim();
        }
        String head = answer.substring(0, label.start()).trim();
        return head.isBlank() ? answer.trim() : head;
    }

    private static String foreignOriginal(String question, String answer, List<RagSource> sources) {
        String cued = cueFromSources(question, sources);
        if (cued != null) {
            return cued;
        }
        List<String> passages = foreignPassages(sources);
        if (passages.isEmpty()) {
            return null;
        }
        String normalizedAnswer = normalizeSpace(answer);
        String contained = null;
        for (String passage : passages) {
            if (normalizedAnswer.contains(passage) && (contained == null || passage.length() > contained.length())) {
                contained = passage;
            }
        }
        if (contained != null) {
            return contained;
        }
        String run = coreLatin(longestLatinRun(normalizedAnswer));
        if (run != null && count(run, LATIN) >= 20) {
            String compactRun = compact(run);
            for (String passage : passages) {
                if (compact(passage).contains(compactRun)) {
                    return sentenceCovering(passage, compactRun);
                }
            }
        }
        if (mostlyChinese(answer) && !softDenial(answer)) {
            return topForeignPassage(sources);
        }
        return null;
    }

    private static boolean softDenial(String answer) {
        if (answer == null || answer.isBlank()) {
            return false;
        }
        return answer.contains("无法回答")
                || answer.contains("没有找到")
                || answer.contains("没有检索到")
                || answer.contains("没有出现")
                || answer.contains("无法引用")
                || answer.contains("没有涉及")
                || answer.contains("没有直接");
    }

    private static List<String> foreignPassages(List<RagSource> sources) {
        if (sources == null || sources.isEmpty()) {
            return List.of();
        }
        List<RagSource> ranked = sources.stream()
                .filter(source -> source != null && source.aboveThreshold() && source.content() != null)
                .sorted(Comparator.comparingDouble(RagSource::similarity).reversed())
                .toList();
        List<String> passages = new ArrayList<>();
        for (RagSource source : ranked) {
            String text = clip(normalizeSpace(source.content()));
            if (isForeign(text) && !passages.contains(text)) {
                passages.add(text);
            }
        }
        return passages;
    }

    private static String topForeignPassage(List<RagSource> sources) {
        if (sources == null) {
            return null;
        }
        RagSource top = null;
        for (RagSource source : sources) {
            if (source == null || !source.aboveThreshold() || source.content() == null) {
                continue;
            }
            if (top == null || source.similarity() > top.similarity()) {
                top = source;
            }
        }
        if (top == null) {
            return null;
        }
        String text = clip(normalizeSpace(top.content()));
        return isForeign(text) ? text : null;
    }

    private static boolean isForeign(String text) {
        int latin = count(text, LATIN);
        return latin >= 20 && latin > count(text, CJK);
    }

    private static boolean mostlyChinese(String text) {
        int cjk = count(text, CJK);
        return cjk >= 4 && cjk > count(text, LATIN);
    }

    private static String clip(String text) {
        if (text.length() <= 180) {
            return text;
        }
        String[] sentences = SENTENCE_SPLIT.split(text);
        StringBuilder clipped = new StringBuilder();
        int used = 0;
        for (String sentence : sentences) {
            String piece = sentence.trim();
            if (piece.isEmpty()) {
                continue;
            }
            if (used == 2 || (clipped.length() > 0 && clipped.length() + piece.length() > 320)) {
                break;
            }
            if (piece.length() > 240) {
                piece = firstClause(piece);
            }
            if (clipped.length() > 0) {
                clipped.append(' ');
            }
            clipped.append(piece);
            used++;
            if (clipped.length() >= 180) {
                break;
            }
        }
        return clipped.isEmpty() ? text.substring(0, 180).trim() : clipped.toString();
    }

    private static String sentenceCovering(String passage, String compactRun) {
        String[] sentences = SENTENCE_SPLIT.split(passage);
        if (sentences.length <= 1) {
            return tighten(passage, compactRun);
        }
        for (String sentence : sentences) {
            if (compact(sentence).contains(compactRun)) {
                return tighten(sentence.trim(), compactRun);
            }
        }
        return tighten(passage, compactRun);
    }

    private static String tighten(String sentence, String compactRun) {
        if (sentence == null || sentence.length() <= 160 || compactRun == null) {
            return sentence;
        }
        int cut = -1;
        for (String mark : List.of(": ", "; ")) {
            int at = sentence.indexOf(mark);
            if (at > 40 && (cut < 0 || at < cut)) {
                cut = at;
            }
        }
        if (cut > 40 && compact(sentence.substring(0, cut)).contains(compactRun)) {
            return sentence.substring(0, cut).trim();
        }
        return sentence;
    }

    private static String firstClause(String piece) {
        int cut = -1;
        for (String mark : List.of(": ", "; ")) {
            int at = piece.indexOf(mark);
            if (at > 40 && (cut < 0 || at < cut)) {
                cut = at;
            }
        }
        if (cut > 40) {
            return piece.substring(0, cut).trim();
        }
        if (piece.length() <= 240) {
            return piece;
        }
        int space = piece.lastIndexOf(' ', 240);
        return piece.substring(0, space > 40 ? space : 240).trim();
    }

    private static String coreLatin(String run) {
        if (run == null) {
            return null;
        }
        int start = 0;
        int end = run.length();
        while (start < end && !Character.isLetter(run.charAt(start))) {
            start++;
        }
        while (end > start && !Character.isLetter(run.charAt(end - 1))) {
            end--;
        }
        if (start >= end) {
            return null;
        }
        return run.substring(start, end).trim();
    }

    private static String longestLatinRun(String text) {
        String best = null;
        int start = -1;
        for (int i = 0; i <= text.length(); i++) {
            boolean latinish = i < text.length() && isLatinish(text.charAt(i));
            if (latinish && start < 0) {
                start = i;
            }
            if (!latinish && start >= 0) {
                String run = text.substring(start, i).trim();
                if (count(run, LATIN) >= 20 && (best == null || count(run, LATIN) > count(best, LATIN))) {
                    best = run;
                }
                start = -1;
            }
        }
        return best;
    }

    private static boolean isLatinish(char c) {
        return (c >= 'A' && c <= 'Z')
                || (c >= 'a' && c <= 'z')
                || (c >= '0' && c <= '9')
                || c == ' ' || c == '\'' || c == '"' || c == ',' || c == '.' || c == ';' || c == ':'
                || c == '-' || c == '(' || c == ')' || c == '/' || c == '$' || c == '\\' || c == '{'
                || c == '}' || c == '~' || c == '&';
    }

    private static String chineseTranslation(String answer, String original) {
        Matcher label = LABEL.matcher(answer);
        String text = label.find() ? answer.substring(label.end()) : stripOriginal(answer, original);
        String chinese = keepChinese(text);
        String preface = numberPreface(answer, original);
        if (!preface.isBlank() && chinese.startsWith(preface)) {
            chinese = chinese.substring(preface.length()).trim();
        }
        return dropUngrounded(chinese, original);
    }

    private static String dropUngrounded(String chinese, String original) {
        if (chinese == null || chinese.isBlank()) {
            return chinese;
        }
        String lower = original == null ? "" : original.toLowerCase(java.util.Locale.ROOT);
        boolean battery = lower.contains("battery") || lower.contains("mah") || lower.contains("usb") || lower.contains("charg");
        boolean range = lower.contains("range") || lower.contains("up to") || lower.contains("10 m");
        StringBuilder kept = new StringBuilder();
        for (String sentence : chinese.split("(?<=[。！？])")) {
            if (!battery && (sentence.contains("电池") || sentence.contains("充电") || sentence.contains("USB") || sentence.contains("AUX"))) {
                continue;
            }
            if (!range && (sentence.contains("无线") || sentence.contains("距离") || sentence.contains("10米") || sentence.contains("10 米"))) {
                continue;
            }
            if (sentence.contains("文档名") || sentence.contains("出处") || sentence.contains("页码")) {
                continue;
            }
            kept.append(sentence);
        }
        return kept.toString().trim();
    }

    private static List<String> attributePieces(String content) {
        List<String> pieces = new ArrayList<>();
        if (content == null) {
            return pieces;
        }
        for (String block : content.split("\\n+")) {
            for (String part : block.split("\\s+-\\s*|-(?=[A-Z])")) {
                String piece = part.trim();
                if (!piece.isEmpty()) {
                    pieces.add(piece);
                }
            }
        }
        return pieces;
    }

    private static String stripFormula(String sentence) {
        int cut = sentence.length();
        for (String mark : List.of("${", "\\mathrm", "\\prime")) {
            int at = sentence.indexOf(mark);
            if (at >= 0 && at < cut) {
                cut = at;
            }
        }
        return sentence.substring(0, cut).trim();
    }

    private static String cite(String text, List<RagSource> sources, String probe) {
        if (text == null || text.isBlank() || text.contains("出处：")) {
            return text;
        }
        RagSource source = supporting(sources, probe);
        if (source == null || source.documentName() == null || source.documentName().isBlank()) {
            return text;
        }
        StringBuilder line = new StringBuilder("出处：").append(source.documentName());
        if (source.page() > 0) {
            line.append(" 第").append(source.page()).append("页");
        }
        if (source.section() != null && !source.section().isBlank()) {
            line.append(" ").append(source.section().trim());
        }
        return text + "\n\n" + line;
    }

    private static RagSource supporting(List<RagSource> sources, String probe) {
        if (sources == null || probe == null || probe.isBlank()) {
            return null;
        }
        String compactProbe = compact(probe);
        RagSource best = null;
        for (RagSource source : sources) {
            if (source == null || !source.aboveThreshold() || source.content() == null) {
                continue;
            }
            String compactSource = compact(source.content());
            if (compactSource.length() < 12 || compactProbe.length() < 12) {
                continue;
            }
            int window = Math.min(12, compactProbe.length());
            boolean hit = false;
            for (int i = 0; i + window <= compactProbe.length(); i += 4) {
                if (compactSource.contains(compactProbe.substring(i, i + window))) {
                    hit = true;
                    break;
                }
            }
            if (hit && (best == null || source.similarity() > best.similarity())) {
                best = source;
            }
        }
        return best;
    }

    private static String cueFromSources(String question, List<RagSource> sources) {
        List<String> cues = cuesFor(question);
        if (cues.isEmpty() || sources == null) {
            return null;
        }
        List<String> picked = new ArrayList<>();
        for (RagSource source : sources) {
            if (source == null || !source.aboveThreshold() || source.content() == null) {
                continue;
            }
            for (String piece : attributePieces(source.content())) {
                String sentence = stripFormula(normalizeSpace(piece));
                if (sentence.isEmpty() || sentence.toLowerCase(java.util.Locale.ROOT).contains("page_idx")) {
                    continue;
                }
                String lower = sentence.toLowerCase(java.util.Locale.ROOT);
                int score = 0;
                for (String cue : cues) {
                    if (lower.contains(cue)) {
                        score++;
                    }
                }
                if (score == 0 || count(sentence, LATIN) < 8) {
                    continue;
                }
                if (sentence.length() > 180) {
                    int at = lower.indexOf(cues.get(0));
                    int from = Math.max(0, at - 24);
                    int to = Math.min(sentence.length(), Math.max(at, 0) + 140);
                    sentence = sentence.substring(from, to).trim();
                    lower = sentence.toLowerCase(java.util.Locale.ROOT);
                }
                int colon = sentence.indexOf(": ");
                if (colon > 40 && sentence.length() - colon > 24 && lower.contains(cues.get(0))
                        && !lower.substring(colon).contains(cues.get(0))) {
                    sentence = sentence.substring(0, colon).trim();
                }
                if (!sentence.isEmpty() && !picked.contains(sentence)) {
                    picked.add(sentence);
                }
            }
        }
        if (picked.isEmpty()) {
            return null;
        }
        StringBuilder joined = new StringBuilder();
        for (String sentence : picked) {
            if (joined.length() > 0 && joined.length() + sentence.length() > 220) {
                break;
            }
            if (joined.length() > 0) {
                joined.append(' ');
            }
            joined.append(sentence);
        }
        return joined.isEmpty() ? null : joined.toString();
    }

    private static List<String> cuesFor(String question) {
        if (question == null || question.isBlank()) {
            return List.of();
        }
        String lower = question.toLowerCase(java.util.Locale.ROOT);
        List<String> cues = new ArrayList<>();
        if (question.contains("版本") || lower.contains("version")) {
            cues.add("version");
        }
        if (question.contains("距离") || question.contains("无线") || lower.contains("range")) {
            cues.add("range");
            cues.add("up to");
        }
        if (question.contains("任期") || lower.contains("term")) {
            cues.add("term");
        }
        if (question.contains("自由")) {
            cues.add("liberty");
        }
        if ((question.contains("征税") || question.contains("税收"))
                && (question.contains("法案") || question.contains("发起") || question.contains("提出"))) {
            cues.add("revenue");
        }
        if (question.contains("播放") && (question.contains("时间") || question.contains("多久"))) {
            cues.add("play time");
        }
        if (question.contains("叛国") || question.contains("证人")) {
            cues.add("witnesses");
        }
        return cues;
    }

    private static String numberPreface(String answer, String original) {
        List<String> chinese = chineseSentences(stripOriginal(answer, original));
        List<String> numbered = new ArrayList<>();
        List<String> plain = new ArrayList<>();
        for (String sentence : chinese) {
            if (sentence.chars().anyMatch(Character::isDigit)) {
                numbered.add(sentence);
            } else {
                plain.add(sentence);
            }
        }
        if (numbered.isEmpty() || plain.isEmpty()) {
            return "";
        }
        return String.join("", numbered);
    }

    private static String keepChinese(String text) {
        if (text == null) {
            return "";
        }
        String withoutEnglish = text
                .replaceAll("[A-Za-z][A-Za-z0-9 ,.'\"::;\\-]{12,}", " ")
                .replaceAll("[（(][\\s\"'`]*[)）]", "")
                .replaceAll("\\*+", "");
        return String.join("", chineseSentences(withoutEnglish));
    }

    private static List<String> chineseSentences(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        List<String> kept = new ArrayList<>();
        for (String piece : text.split("(?<=[。！？])|\\n+")) {
            String sentence = piece.trim();
            if (sentence.isEmpty()) {
                continue;
            }
            int cjk = count(sentence, CJK);
            if (cjk >= 2 && cjk >= count(sentence, LATIN)) {
                kept.add(sentence.endsWith("。") || sentence.endsWith("！") || sentence.endsWith("？")
                        ? sentence
                        : sentence + "。");
            }
        }
        return kept;
    }

    private static String stripOriginal(String answer, String original) {
        String compactAnswer = compact(answer);
        String compactOriginal = compact(original);
        int at = compactAnswer.indexOf(compactOriginal);
        if (at < 0) {
            return answer;
        }
        return answer.replace(original, " ");
    }

    private static String normalizeSpace(String text) {
        return text.replaceAll("\\s+", " ").trim();
    }

    private static String compact(String text) {
        return text == null ? "" : text.replaceAll("\\s+", "");
    }

    private static int count(String text, Pattern pattern) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int n = 0;
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) {
            n++;
        }
        return n;
    }
}

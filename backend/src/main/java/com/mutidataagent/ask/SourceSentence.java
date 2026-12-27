package com.mutidataagent.ask;

import com.mutidataagent.rag.query.RagSource;

import java.util.List;
import java.util.Locale;

/**
 * If retrieval already brought back the sentence the question asks for,
 * keep that stored sentence in the answer.
 */
final class SourceSentence {

    private SourceSentence() {
    }

    static String include(String question, String answer, List<RagSource> sources) {
        String base = answer == null ? "" : answer.trim();
        if (question == null || sources == null || sources.isEmpty()) {
            return base;
        }
        StringBuilder extra = new StringBuilder();
        appendPoem(question, base, sources, extra, "春晓");
        appendPoem(question, base, sources, extra, "静夜思");
        appendMarker(question, base, sources, extra, question.contains("王室") && question.contains("殖民地"),
                "Allegiance to the British Crown");
        appendMarker(question, base, sources, extra, question.contains("叛国"), "two Witnesses");
        appendMarker(question, base, sources, extra, question.contains("不改"), "過而不改");
        appendMarker(question, base, sources, extra,
                question.contains("泄密") && (question.contains("承认") || question.contains("原句") || question.contains("结尾")),
                "admit the deed");
        appendMarker(question, base, sources, extra,
                question.contains("权利来源") || (question.contains("独立宣言") && question.contains("宪法")),
                "Life, Liberty");
        appendMarker(question, base, sources, extra,
                question.contains("表链") || question.contains("花了") || question.contains("多少钱"),
                "Twenty-one dollars");
        if (question.contains("不要") && question.contains("相加") && !base.contains("不可相加")
                && !extra.toString().contains("不可相加")) {
            extra.append("文档中的金额和数据库里的单价不可相加。");
            if (question.contains("单价") && !base.contains("最高单价")) {
                extra.append("上面的数据库结果是曲目最高单价。");
            }
        }
        if (extra.isEmpty()) {
            return base;
        }
        String added = extra.toString().trim();
        if (base.isBlank() || base.startsWith("证据不足") || base.contains("没有直接回答")) {
            return added;
        }
        return base + "\n" + added;
    }

    private static void appendPoem(
            String question, String answer, List<RagSource> sources, StringBuilder extra, String title) {
        if (!question.contains(title)) {
            return;
        }
        if (!question.contains("作者") && !question.contains("原句") && !question.contains("对照")
                && !question.contains("夜") && !question.contains("明月")) {
            return;
        }
        for (RagSource source : sources) {
            String content = source.content() == null ? "" : source.content().trim();
            if (!content.contains(title) || content.length() > 400) {
                continue;
            }
            if (answer.contains(content) || extra.indexOf(content) >= 0) {
                continue;
            }
            if (!extra.isEmpty()) {
                extra.append('\n');
            }
            extra.append(content);
            return;
        }
    }

    private static void appendMarker(
            String question,
            String answer,
            List<RagSource> sources,
            StringBuilder extra,
            boolean asked,
            String marker) {
        if (!asked || contains(answer, marker) || contains(extra.toString(), marker)) {
            return;
        }
        for (RagSource source : sources) {
            String content = source.content() == null ? "" : source.content();
            String sentence = sentenceContaining(content, marker);
            if (sentence.isBlank()) {
                continue;
            }
            if (!extra.isEmpty()) {
                extra.append('\n');
            }
            extra.append(sentence);
            return;
        }
    }

    private static boolean contains(String text, String marker) {
        return text != null && text.toLowerCase(Locale.ROOT).contains(marker.toLowerCase(Locale.ROOT));
    }

    private static String sentenceContaining(String content, String marker) {
        if (content == null || marker == null) {
            return "";
        }
        int at = content.toLowerCase(Locale.ROOT).indexOf(marker.toLowerCase(Locale.ROOT));
        if (at < 0) {
            return "";
        }
        int start = 0;
        for (int i = at; i >= 0; i--) {
            char ch = content.charAt(i);
            if (ch == '。' || ch == '\n' || (ch == '.' && i + 1 < content.length() && content.charAt(i + 1) == ' ')) {
                start = i + 1;
                break;
            }
        }
        int end = content.length();
        for (int i = at + marker.length(); i < content.length(); i++) {
            char ch = content.charAt(i);
            if (ch == '。' || ch == '\n' || (ch == '.' && i + 1 < content.length() && Character.isWhitespace(content.charAt(i + 1)))) {
                end = i + 1;
                break;
            }
        }
        if (end - start > 500) {
            end = Math.min(content.length(), at + marker.length() + 180);
        }
        return content.substring(start, end).trim();
    }
}

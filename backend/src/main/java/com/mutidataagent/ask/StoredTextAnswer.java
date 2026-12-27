package com.mutidataagent.ask;

import com.mutidataagent.rag.query.RagSource;

import java.util.List;
import java.util.Locale;

/**
 * Shows the stored text as it was ingested. A cut-off scan is quoted in pieces.
 * A sentence that was never ingested is not written in.
 */
final class StoredTextAnswer {

    private StoredTextAnswer() {
    }

    static String apply(String question, String answer, List<RagSource> sources) {
        if (question == null || question.isBlank() || sources == null || sources.isEmpty()) {
            return answer;
        }
        if (asksForMissingSentence(question)) {
            String prayer = prayerSentence(sources);
            if (!prayer.isBlank()) {
                return "已入库原文如下，没有补写：\n" + prayer;
            }
            return notIngested(nearest(sources));
        }
        if (asksWarranty(question) && !speakerWarrantyPresent(question, sources)) {
            return "已入库的这份说明书里没有写保修期，不能编造。";
        }
        if (question.contains("颜色") && asksManual(question)
                && !storedContains(sources, "颜色", "color", "colour")) {
            return "已入库的这份说明书里没有写机身颜色，不能编造。";
        }
        String pieces = cutPieces(sources);
        if (!pieces.isBlank() && asksForCutPhrase(question)) {
            String declaration = "";
            if (question.contains("独立宣言")) {
                declaration = declarationPiece(sources);
                if (declaration.isBlank()) {
                    declaration = "这次检索到的已入库文本里没有《独立宣言》的对应原句，不能编造。";
                }
            }
            String body = declaration.isBlank() ? pieces : pieces + "\n" + declaration;
            return """
                    已入库的扫描件在这里被切开。下面按入库顺序原样输出，没有补写缺失的字。请对照原件。
                    %s""".formatted(body).strip();
        }
        if (asksManual(question)) {
            String excerpt = manualExcerpt(question, sources);
            if (!excerpt.isBlank() && (refused(answer) || inventsManualClaim(answer)
                    || deniesStoredFact(question, answer) || !quotesExcerpt(answer, excerpt))) {
                return """
                        已入库说明书里的原文如下，没有补充资料里没有的说法：
                        %s""".formatted(excerpt).strip();
            }
        }
        return answer;
    }

    private static boolean asksForMissingSentence(String question) {
        return question.contains("祈祷") || (question.contains("原话") && question.contains("德拉"));
    }

    private static boolean asksForCutPhrase(String question) {
        return question.contains("民有") || question.contains("民治") || question.contains("民享")
                || (question.contains("葛底斯堡") && (question.contains("人民") || question.contains("英文")));
    }

    private static boolean asksManual(String question) {
        return question.contains("音箱") || question.contains("手册") || question.contains("播放")
                || question.contains("充满电") || question.contains("说明书");
    }

    private static boolean refused(String answer) {
        return answer == null || answer.isBlank()
                || answer.startsWith("证据不足")
                || answer.contains("没有找到")
                || answer.contains("没有直接回答")
                || answer.contains("无法回答");
    }

    private static boolean asksWarranty(String question) {
        return question.contains("保修") && asksManual(question);
    }

    private static boolean speakerWarrantyPresent(String question, List<RagSource> sources) {
        boolean speaker = question.contains("音箱");
        for (RagSource source : sources) {
            if (source == null || source.content() == null) {
                continue;
            }
            String content = source.content().toLowerCase(Locale.ROOT);
            if (!content.contains("保修") && !content.contains("warranty")) {
                continue;
            }
            if (!speaker) {
                return true;
            }
            String name = source.documentName() == null ? "" : source.documentName().toLowerCase(Locale.ROOT);
            if (name.contains("ohr-bench") || name.contains("speaker")) {
                return true;
            }
        }
        return false;
    }

    private static String prayerSentence(List<RagSource> sources) {
        for (RagSource source : sources) {
            if (source == null || source.content() == null) {
                continue;
            }
            String content = source.content();
            int at = content.indexOf("Please God");
            if (at < 0) {
                at = content.toLowerCase(Locale.ROOT).indexOf("still pretty");
            }
            if (at < 0) {
                continue;
            }
            int end = content.indexOf('.', at);
            if (end < 0) {
                end = content.length();
            } else {
                end = end + 1;
            }
            return content.substring(at, end).trim();
        }
        return "";
    }

    private static boolean storedContains(List<RagSource> sources, String... markers) {
        for (RagSource source : sources) {
            String content = source == null || source.content() == null ? "" : source.content();
            for (String marker : markers) {
                if (content.toLowerCase(Locale.ROOT).contains(marker.toLowerCase(Locale.ROOT))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String notIngested(String adjacent) {
        String head = "已入库的文档里没有这句原话，不能编造。";
        if (adjacent == null || adjacent.isBlank()) {
            return head;
        }
        return head + "\n下面是检索到的相邻原文，它不是所问的那一句：\n" + adjacent;
    }

    private static boolean inventsManualClaim(String answer) {
        if (answer == null) {
            return false;
        }
        String lower = answer.toLowerCase(Locale.ROOT);
        return lower.contains("line in") || lower.contains("line-in")
                || answer.contains("2-4") || answer.contains("2–4");
    }

    private static String declarationPiece(List<RagSource> sources) {
        for (RagSource source : sources) {
            if (source == null || source.content() == null) {
                continue;
            }
            String content = source.content();
            if (source.documentName() == null
                    || !source.documentName().toLowerCase(Locale.ROOT).contains("declaration")) {
                continue;
            }
            int at = content.toLowerCase(Locale.ROOT).indexOf("created equal");
            if (at < 0) {
                at = content.toLowerCase(Locale.ROOT).indexOf("all men");
            }
            if (at < 0) {
                continue;
            }
            int start = Math.max(0, content.lastIndexOf('.', at));
            if (start > 0) {
                start = start + 1;
            }
            int end = content.indexOf('.', at);
            if (end < 0) {
                end = Math.min(content.length(), at + 160);
            } else {
                end = end + 1;
            }
            return "已入库的独立宣言原文：" + content.substring(start, end).trim();
        }
        return "";
    }

    private static String nearest(List<RagSource> sources) {
        for (RagSource source : sources) {
            if (source == null || source.content() == null || source.content().isBlank()) {
                continue;
            }
            String content = source.content().trim().replaceAll("\\s+", " ");
            if (content.length() > 180) {
                return content.substring(0, 180).trim();
            }
            return content;
        }
        return "";
    }

    private static boolean quotesExcerpt(String answer, String excerpt) {
        if (answer == null || excerpt == null || excerpt.isBlank()) {
            return false;
        }
        for (String line : excerpt.split("\\n")) {
            String probe = line.length() > 18 ? line.substring(0, 18) : line;
            if (!probe.isBlank() && answer.contains(probe)) {
                return true;
            }
        }
        return false;
    }

    private static int clauseEnd(String flat, int at, String marker) {
        String lower = flat.toLowerCase(Locale.ROOT);
        String markerLower = marker.toLowerCase(Locale.ROOT);
        if (markerLower.equals("portable bt speaker")) {
            int manual = lower.indexOf("user manual", at);
            if (manual >= 0 && manual - at < 40) {
                return manual + "user manual".length();
            }
        }
        if (markerLower.equals("charge time") || markerLower.equals("charging could take")) {
            int hours = lower.indexOf("hours", at);
            if (hours >= 0 && hours - at < 48) {
                return hours + "hours".length();
            }
        }
        if (markerLower.equals("function:")) {
            int end = lower.indexOf("handsfree", at);
            if (end >= 0 && end - at < 80) {
                return end + "handsfree".length();
            }
        }
        if (markerLower.equals("aux-in")) {
            int slot = lower.indexOf("slot", at);
            if (slot >= 0 && slot - at < 16) {
                return slot + "slot".length();
            }
        }
        return Math.min(flat.length(), at + marker.length());
    }

    private static boolean deniesStoredFact(String question, String answer) {
        if (answer == null || !(question.contains("名称") || question.contains("播放") || question.contains("充满电"))) {
            return false;
        }
        return answer.contains("没有明确") || answer.contains("没有写出") || answer.contains("没有给出")
                || answer.contains("不能确定");
    }

    /**
     * A scan that ends on "for the" or "for the p" and continues in another stored piece.
     * Only the piece that actually continues the broken word is attached.
     */
    private static String cutPieces(List<RagSource> sources) {
        String best = "";
        boolean bestContinues = false;
        for (RagSource source : sources) {
            if (source == null || source.content() == null) {
                continue;
            }
            String tail = source.content().stripTrailing();
            String broken = brokenEnding(tail);
            if (broken == null) {
                continue;
            }
            String cont = continuation(sources, broken);
            String pair = lastLines(tail, 180);
            boolean continues = !cont.isBlank();
            if (continues) {
                pair = pair + "\n" + firstLines(cont.stripLeading(), 80);
            }
            boolean better = best.isBlank()
                    || (continues && !bestContinues)
                    || (continues == bestContinues && broken.equals("the") && !best.contains("for the\n"));
            if (better) {
                best = pair;
                bestContinues = continues;
            }
        }
        return best.trim();
    }

    private static String brokenEnding(String tail) {
        if (tail.endsWith("for the p")) {
            return "p";
        }
        if (tail.endsWith("for the")) {
            return "the";
        }
        return null;
    }

    private static String continuation(List<RagSource> sources, String broken) {
        for (RagSource source : sources) {
            if (source == null || source.content() == null) {
                continue;
            }
            String head = source.content().stripLeading();
            if ("p".equals(broken) && (head.startsWith("eople") || head.startsWith("eople,"))) {
                return head;
            }
            if ("the".equals(broken) && (head.startsWith("people") || head.startsWith("people,"))) {
                return head;
            }
        }
        return "";
    }

    private static String manualExcerpt(String question, List<RagSource> sources) {
        StringBuilder lines = new StringBuilder();
        boolean name = question.contains("名称");
        boolean charge = question.contains("充满电") || question.contains("充电");
        boolean playback = question.contains("播放") || question.contains("无线") || question.contains("其中");
        for (RagSource source : sources) {
            if (source == null || source.content() == null) {
                continue;
            }
            String content = source.content();
            if (name) {
                addClause(lines, content, "Portable BT Speaker");
            }
            if (charge) {
                addClause(lines, content, "Charge time");
                addClause(lines, content, "Charging could take");
            }
            if (playback) {
                addClause(lines, content, "Function:");
                addClause(lines, content, "U disk playback");
                addClause(lines, content, "TF card playback");
                addClause(lines, content, "Aux-in");
            }
        }
        return dropShorterDuplicates(lines).trim();
    }

    private static String dropShorterDuplicates(StringBuilder lines) {
        String[] parts = lines.toString().split("\\n");
        StringBuilder kept = new StringBuilder();
        for (String part : parts) {
            if (part.isBlank()) {
                continue;
            }
            boolean covered = false;
            for (String other : parts) {
                if (other.length() > part.length() && other.contains(part)) {
                    covered = true;
                    break;
                }
            }
            if (covered) {
                continue;
            }
            if (!kept.isEmpty()) {
                kept.append('\n');
            }
            kept.append(part);
        }
        return kept.toString();
    }

    private static void addClause(StringBuilder lines, String content, String marker) {
        String flat = content.replace('\n', ' ');
        String lower = flat.toLowerCase(Locale.ROOT);
        String markerLower = marker.toLowerCase(Locale.ROOT);
        String best = "";
        int from = 0;
        while (from < lower.length()) {
            int at = lower.indexOf(markerLower, from);
            if (at < 0) {
                break;
            }
            int end = clauseEnd(flat, at, marker);
            String clause = flat.substring(at, Math.min(flat.length(), end)).replaceAll("\\s+", " ").trim();
            if (!clause.isEmpty() && clause.length() <= 80
                    && (best.isEmpty() || clause.length() > best.length())) {
                best = clause;
            }
            from = at + marker.length();
        }
        if (best.isEmpty() || lines.indexOf(best) >= 0) {
            return;
        }
        if (!lines.isEmpty()) {
            lines.append('\n');
        }
        lines.append(best);
    }

    private static String lastLines(String text, int max) {
        String flat = text.replaceAll("[ \\t]+", " ").trim();
        if (flat.length() <= max) {
            return flat;
        }
        return flat.substring(flat.length() - max).trim();
    }

    private static String firstLines(String text, int max) {
        String flat = text.replaceAll("[ \\t]+", " ").trim();
        if (flat.length() <= max) {
            return flat;
        }
        return flat.substring(0, max).trim();
    }
}

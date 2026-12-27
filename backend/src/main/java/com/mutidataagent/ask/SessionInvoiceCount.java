package com.mutidataagent.ask;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A later turn that says "结合" an earlier invoice count must keep the count
 * already returned by SQL in this session. A new tool call sometimes drops the
 * customer filter or answers from a document and invents another number.
 */
final class SessionInvoiceCount {

    private static final Pattern YEAR = Pattern.compile("(?:19|20)\\d{2}");
    private static final Pattern STORED_COUNT = Pattern.compile("InvoiceCount=(\\d+)");

    private SessionInvoiceCount() {
    }

    /**
     * A later count can stay correct and still repeat an earlier count in the
     * explanation. Drop those stale measure words when this turn's SQL already
     * produced the number to keep.
     */
    static String omitStaleMeasures(String answer, List<ConversationTurn> history, Set<String> currentNumbers) {
        if (answer == null || answer.isBlank() || history == null || currentNumbers == null || currentNumbers.isEmpty()) {
            return answer;
        }
        Set<String> stale = new LinkedHashSet<>();
        for (ConversationTurn turn : history) {
            if (turn.sqlSummary() == null) {
                continue;
            }
            Matcher matcher = Pattern.compile("(?<!\\d)(\\d+)").matcher(turn.sqlSummary());
            while (matcher.find()) {
                String number = matcher.group(1);
                if (!currentNumbers.contains(number)) {
                    stale.add(number);
                }
            }
        }
        if (stale.isEmpty()) {
            return answer;
        }
        String[] sentences = answer.split("(?<=[。！？；\\n])");
        StringBuilder kept = new StringBuilder();
        for (String sentence : sentences) {
            boolean mentionsStale = false;
            boolean mentionsCurrent = false;
            for (String number : stale) {
                if (sentence.matches("(?s).*?(?<!\\d)" + Pattern.quote(number) + "\\s*[张張].*")) {
                    mentionsStale = true;
                }
            }
            for (String number : currentNumbers) {
                if (sentence.matches("(?s).*?(?<!\\d)" + Pattern.quote(number) + "\\s*[张張].*")) {
                    mentionsCurrent = true;
                }
            }
            if (mentionsStale && !mentionsCurrent) {
                continue;
            }
            String cleaned = sentence;
            if (mentionsStale) {
                for (String number : stale) {
                    cleaned = cleaned.replaceAll(
                            "（[^）\\n]*?(?<!\\d)" + Pattern.quote(number) + "\\s*[张張][^）\\n]*）", "");
                    cleaned = cleaned.replaceAll(
                            "(?<!\\d)" + Pattern.quote(number) + "\\s*[张張]", "");
                }
            }
            kept.append(cleaned);
        }
        String result = kept.toString().replaceAll("（\\s*）", "").replaceAll("[，,]{2,}", "，").trim();
        return result.isEmpty() ? answer : result;
    }

    static String bind(String question, List<ConversationTurn> history, String answer) {
        if (question == null || answer == null || answer.isBlank() || history == null || history.isEmpty()) {
            return answer;
        }
        if (!question.contains("结合") || !asksInvoiceCount(question) || !asksDocument(question)) {
            return answer;
        }
        String year = yearIn(question);
        if (year == null) {
            return answer;
        }
        String count = priorCount(history, year);
        if (count == null) {
            return answer;
        }
        String replaced = replaceCount(answer, year, count);
        if (!replaced.equals(answer)) {
            return replaced;
        }
        if (answer.contains(count + " 张") || answer.contains(count + "张")) {
            return answer;
        }
        return answer + "\n" + year + "年发票张数为 " + count + " 张。";
    }

    private static boolean asksInvoiceCount(String question) {
        return question.contains("发票")
                && (question.contains("张数") || question.contains("多少张") || question.contains("几张"));
    }

    private static boolean asksDocument(String question) {
        return question.contains("手册") || question.contains("蓝牙") || question.contains("文档");
    }

    private static String yearIn(String question) {
        Matcher matcher = YEAR.matcher(question);
        String year = null;
        while (matcher.find()) {
            year = matcher.group();
        }
        return year;
    }

    private static String priorCount(List<ConversationTurn> history, String year) {
        String count = null;
        for (ConversationTurn turn : history) {
            if (turn.sqlSummary() == null || turn.resolvedQuestion() == null) {
                continue;
            }
            if (!turn.resolvedQuestion().contains(year) || !turn.resolvedQuestion().contains("发票")) {
                continue;
            }
            Matcher matcher = STORED_COUNT.matcher(turn.sqlSummary());
            if (matcher.find()) {
                count = matcher.group(1);
            }
        }
        return count;
    }

    private static String replaceCount(String answer, String year, String count) {
        Pattern stated = Pattern.compile(
                "(?:" + year + "\\s*年|发票)[^。\\n]{0,40}?(\\d+)\\s*张");
        Matcher matcher = stated.matcher(answer);
        StringBuffer buffer = new StringBuffer();
        boolean changed = false;
        while (matcher.find()) {
            String replacement = matcher.group();
            if (!matcher.group(1).equals(count)) {
                changed = true;
                int start = matcher.start(1) - matcher.start();
                int end = matcher.end(1) - matcher.start();
                replacement = replacement.substring(0, start) + count + replacement.substring(end);
            }
            matcher.appendReplacement(buffer, Matcher.quoteReplacement(replacement));
        }
        if (!changed) {
            return answer;
        }
        matcher.appendTail(buffer);
        return buffer.toString();
    }
}

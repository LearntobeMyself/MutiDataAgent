package com.mutidataagent.ask;

import com.mutidataagent.nl2sql.Nl2SqlResponse;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Decides when a question needs the database result and a document lookup,
 * and builds the document question from names the SQL actually returned.
 * The model is allowed to stop after SQL; this hop does not wait for that choice.
 */
final class CrossSourceFollowUp {

    static final String DOCUMENT_NOT_QUERIED = "文档未查";

    private static final Pattern DOCUMENT_HOP = Pattern.compile(
            "再根据文档|并根据文档|结合文档|对照文档|文档说明|文档里|文档中|根据文档|知识库|手册");

    private CrossSourceFollowUp() {
    }

    static boolean needsDocumentAfterSql(String question) {
        if (question != null && DOCUMENT_HOP.matcher(question).find()) {
            return true;
        }
        if (question == null) {
            return false;
        }
        boolean story = question.contains("德拉") || question.contains("表链");
        boolean database = question.contains("数据库") || question.contains("曲目") || question.contains("单价");
        return story && database;
    }

    static String documentQuestion(String userQuestion, Nl2SqlResponse sql) {
        String clause = documentClause(userQuestion);
        List<String> names = names(sql);
        if (names.isEmpty()) {
            return clause;
        }
        return "关于" + String.join("、", names) + "。" + clause;
    }

    static List<String> names(Nl2SqlResponse sql) {
        if (sql == null || sql.rows() == null) {
            return List.of();
        }
        List<String> found = new ArrayList<>();
        for (Map<String, Object> row : sql.rows()) {
            if (row == null) {
                continue;
            }
            for (Map.Entry<String, Object> entry : row.entrySet()) {
                if (!isNameColumn(entry.getKey())) {
                    continue;
                }
                String value = textValue(entry.getValue());
                if (value == null || found.contains(value)) {
                    continue;
                }
                found.add(value);
                if (found.size() == 3) {
                    return List.copyOf(found);
                }
            }
        }
        return List.copyOf(found);
    }

    private static String documentClause(String userQuestion) {
        String question = userQuestion == null ? "" : userQuestion.trim();
        int index = earliest(question, "再根据", "并根据", "结合文档", "对照文档", "根据文档", "文档说明", "文档里", "文档中", "知识库", "手册");
        String clause = index >= 0 ? question.substring(index).trim() : question;
        if (clause.length() > 400) {
            return clause.substring(0, 400);
        }
        return clause.isEmpty() ? "请根据已入库文档说明。" : clause;
    }

    private static int earliest(String text, String... markers) {
        int found = -1;
        for (String marker : markers) {
            int index = text.indexOf(marker);
            if (index >= 0 && (found < 0 || index < found)) {
                found = index;
            }
        }
        return found;
    }

    private static boolean isNameColumn(String key) {
        if (key == null || key.isBlank()) {
            return false;
        }
        String normalized = key.toLowerCase(Locale.ROOT);
        if (normalized.contains("file")) {
            return false;
        }
        return normalized.equals("name")
                || normalized.equals("title")
                || normalized.equals("artist")
                || normalized.endsWith("name")
                || normalized.endsWith("title")
                || normalized.endsWith("artist");
    }

    private static String textValue(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty() || text.length() > 80 || text.chars().allMatch(Character::isDigit)) {
            return null;
        }
        return text;
    }
}

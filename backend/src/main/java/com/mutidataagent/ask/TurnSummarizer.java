package com.mutidataagent.ask;

import com.mutidataagent.nl2sql.Nl2SqlResponse;
import com.mutidataagent.rag.query.RagAnswer;
import com.mutidataagent.rag.query.RagSource;
import com.mutidataagent.tool.ToolResult;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class TurnSummarizer {

    /** Store concrete row entities only when the result set is small enough to reuse. */
    static final int MAX_RESULT_ENTITIES = 50;

    private TurnSummarizer() {
    }

    public static ConversationTurn summarize(
            String question,
            String resolvedQuestion,
            Map<String, String> slots,
            AskResponse response) {
        String sqlSummary = null;
        String documentSummary = null;
        String referent = null;
        String referentKind = null;
        List<String> resultEntities = List.of();
        if (response != null && response.toolResults() != null) {
            for (ToolResult toolResult : response.toolResults()) {
                if (toolResult.data() instanceof Nl2SqlResponse sql && sql.error() == null) {
                    sqlSummary = sqlSummary(sql);
                    String found = referentOf(sql);
                    if (found != null) {
                        referent = found;
                        referentKind = kindOf(resolvedQuestion, sql);
                    }
                    List<String> entities = resultEntitiesOf(sql);
                    if (!entities.isEmpty()) {
                        resultEntities = entities;
                    }
                }
                if (toolResult.data() instanceof RagAnswer rag && rag.error() == null) {
                    documentSummary = documentSummary(rag);
                }
            }
        }
        if (sqlSummary == null && response != null && response.result() instanceof Nl2SqlResponse sql && sql.error() == null) {
            sqlSummary = sqlSummary(sql);
            String found = referentOf(sql);
            if (found != null) {
                referent = found;
                referentKind = kindOf(resolvedQuestion, sql);
            }
            List<String> entities = resultEntitiesOf(sql);
            if (!entities.isEmpty()) {
                resultEntities = entities;
            }
        }
        if (documentSummary == null && response != null && response.result() instanceof RagAnswer rag && rag.error() == null) {
            documentSummary = documentSummary(rag);
        }
        // 「Audioslave有多少张专辑」这类只返回计数列的查询，结果里没有名字列，
        // 指代就从问句里取主语；否则后面「这个乐队/她」会退回更早一轮的首条结果（AC/DC）。
        if (referent == null && sqlSummary != null) {
            String named = FollowUpResolver.namedSubjectOf(
                    resolvedQuestion != null && !resolvedQuestion.isBlank() ? resolvedQuestion : question);
            if (named != null) {
                referent = named;
                referentKind = "person";
            }
        }
        return new ConversationTurn(
                question, resolvedQuestion, slots, sqlSummary, documentSummary, referent, referentKind, resultEntities)
                .withAnswer(response == null ? null : response.answer());
    }

    static String sqlSummary(Nl2SqlResponse sql) {
        if (sql.rows() == null || sql.rows().isEmpty()) {
            return "无结果";
        }
        StringBuilder text = new StringBuilder();
        Map<String, Object> row = sql.rows().get(0);
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (entry.getValue() == null) {
                continue;
            }
            if (text.length() > 0) {
                text.append(", ");
            }
            text.append(entry.getKey()).append('=').append(entry.getValue());
        }
        if (text.length() == 0) {
            return "无结果";
        }
        if (sql.rowCount() > 1) {
            text.append("，共").append(sql.rowCount()).append("行");
        }
        return trim(text.toString(), 400);
    }

    /**
     * Capture entity names from a small multi-row result so follow-ups like
     * 「刚刚找出来的那10个」can constrain to that exact set (not a new TOP-N ranking).
     */
    static List<String> resultEntitiesOf(Nl2SqlResponse sql) {
        if (sql == null || sql.rows() == null || sql.rows().isEmpty()) {
            return List.of();
        }
        int rows = sql.rows().size();
        if (rows < 2 || rows > MAX_RESULT_ENTITIES) {
            return List.of();
        }
        Set<String> names = new LinkedHashSet<>();
        for (Map<String, Object> row : sql.rows()) {
            if (row == null) {
                continue;
            }
            String name = entityNameFromRow(row);
            if (name != null) {
                names.add(name);
            }
        }
        if (names.size() < 2) {
            return List.of();
        }
        return List.copyOf(names);
    }

    private static String entityNameFromRow(Map<String, Object> row) {
        String first = textValue(row.get("FirstName"));
        String last = textValue(row.get("LastName"));
        if (first != null && last != null) {
            return (first + " " + last).trim();
        }
        // Prefer Name / Title / Artist columns
        String[] preferred = {"Name", "ArtistName", "Title", "AlbumTitle", "CustomerName",
                "Customer", "Employee", "Person", "Performer", "Composer"};
        for (String key : preferred) {
            String value = textValue(row.get(key));
            if (value != null) {
                return value;
            }
        }
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            String key = entry.getKey() == null ? "" : entry.getKey().toLowerCase(Locale.ROOT);
            if (!(key.contains("name") || key.contains("title") || key.contains("artist")
                    || key.contains("album") || key.contains("customer") || key.contains("employee")
                    || key.contains("person") || key.contains("performer"))) {
                continue;
            }
            String value = textValue(entry.getValue());
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    static String referentOf(Nl2SqlResponse sql) {
        if (sql.rows() == null || sql.rows().isEmpty()) {
            return null;
        }
        Map<String, Object> row = sql.rows().get(0);
        String first = textValue(row.get("FirstName"));
        String last = textValue(row.get("LastName"));
        if (first != null && last != null) {
            return (first + " " + last).trim();
        }
        String named = null;
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            String key = entry.getKey() == null ? "" : entry.getKey().toLowerCase(Locale.ROOT);
            if (!(key.contains("name") || key.contains("title") || key.contains("artist")
                    || key.contains("album") || key.contains("customer") || key.contains("employee")
                    || key.contains("person") || key.contains("performer"))) {
                continue;
            }
            String value = textValue(entry.getValue());
            if (value != null) {
                named = value;
                break;
            }
        }
        if (named != null) {
            return named;
        }
        return null;
    }

    static String kindOf(String question, Nl2SqlResponse sql) {
        String text = question == null ? "" : question;
        // A metric alias such as album_count must not turn an artist answer into an "album":
        // 「拥有最多专辑的是哪位艺术家」 returns Name + album_count, and 他/她 must still bind to the artist.
        boolean asksPerson = text.contains("艺术家") || text.contains("歌手")
                || text.contains("音乐家") || text.contains("乐队")
                || text.contains("客户") || text.contains("员工");
        boolean albumColumn = false;
        if (sql.rows() != null && !sql.rows().isEmpty()) {
            for (String key : sql.rows().get(0).keySet()) {
                String lower = key == null ? "" : key.toLowerCase(Locale.ROOT);
                if (lower.contains("title") || lower.contains("album")) {
                    albumColumn = true;
                    break;
                }
            }
        }
        if (albumColumn && !asksPerson) {
            return "album";
        }
        if (text.contains("专辑") && !text.contains("艺术家") && !text.contains("歌手")) {
            return "album";
        }
        return "person";
    }

    static String documentSummary(RagAnswer rag) {
        if (rag.sources() == null) {
            return null;
        }
        for (RagSource source : rag.sources()) {
            if (!source.aboveThreshold() || source.content() == null || source.content().isBlank()) {
                continue;
            }
            return trim(source.documentName() + " 第" + source.page() + "页: " + source.content(), 240);
        }
        return null;
    }

    private static String textValue(Object value) {
        if (value == null || value instanceof Number) {
            return null;
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty() || text.matches("-?\\d+(\\.\\d+)?")) {
            return null;
        }
        return text;
    }

    private static String trim(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }
}

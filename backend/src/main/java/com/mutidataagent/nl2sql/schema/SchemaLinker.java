package com.mutidataagent.nl2sql.schema;

import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

/**
 * Deterministic schema linking: business words -> tables -> columns -> join path.
 * The SQL model only receives this linked schema, not the whole database.
 */
@Component
public class SchemaLinker {

    private final SchemaCatalog catalog;

    public SchemaLinker(SchemaCatalog catalog) {
        this.catalog = catalog;
    }

    public SchemaLink link(String question) {
        String normalized = question == null ? "" : question.toLowerCase(Locale.ROOT);
        LinkedHashSet<String> seeds = new LinkedHashSet<>();
        List<String> reasons = new ArrayList<>();
        List<Hit> hits = new ArrayList<>();

        for (TableDef table : catalog.tables()) {
            collect(normalized, table.aliases(), table.name(), table.name(), false, hits);
            if (table.name() != null && table.name().length() >= 2) {
                collect(normalized, List.of(table.name()), table.name(), table.name(), false, hits);
            }
            for (ColumnDef column : table.columns()) {
                collect(normalized, column.aliases(), table.name(), table.name() + "." + column.name(), true, hits);
            }
        }
        for (Hit hit : uncovered(hits)) {
            seeds.add(hit.table());
            reasons.add(hit.alias() + " -> " + hit.label());
        }

        // Fuzzy / near-homophone hits are NOT auto-applied here.
        // AskService asks the user to confirm (see fuzzyCandidates).

        // Growth / YoY questions need a dated measure table (e.g. Invoice), not only
        // an entity name such as Artist. Seed those tables so join paths open.
        if (isGrowthRateQuestion(normalized)) {
            for (String table : temporalMeasureTables()) {
                if (seeds.add(table)) {
                    reasons.add("增长率指标 -> " + table);
                }
            }
        }

        if (seeds.isEmpty()) {
            return SchemaLink.none();
        }

        LinkedHashSet<String> selected = new LinkedHashSet<>(seeds);
        List<String> seedList = List.copyOf(seeds);
        for (int i = 0; i < seedList.size(); i++) {
            for (int j = i + 1; j < seedList.size(); j++) {
                List<String> path = shortestPath(seedList.get(i), seedList.get(j));
                for (String table : path) {
                    if (selected.add(table)) {
                        reasons.add("关联补齐 -> " + table);
                    }
                }
            }
        }

        return render(selected, reasons);
    }

    /**
     * Near-miss tokens (edit distance > 0) that look like catalog aliases.
     * Caller must confirm with the user before treating them as linked entities.
     */
    public List<FuzzyCandidate> fuzzyCandidates(String question) {
        String normalized = question == null ? "" : question.toLowerCase(Locale.ROOT);
        if (normalized.isBlank()) {
            return List.of();
        }
        List<FuzzyCandidate> out = new ArrayList<>();
        java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
        for (Hit hit : uncovered(fuzzyHits(normalized))) {
            // Reconstruct best candidate with distance via betterFuzzy on the token.
            Candidate best = null;
            String token = hit.alias() == null ? "" : hit.alias().toLowerCase(Locale.ROOT);
            if (token.length() < 2 || isStopToken(token)) {
                continue;
            }
            for (TableDef table : catalog.tables()) {
                best = betterFuzzy(best, token, table.aliases(), table.name(), table.name(), false);
                if (table.name() != null && table.name().length() >= 2) {
                    best = betterFuzzy(best, token, List.of(table.name()), table.name(), table.name(), false);
                }
                for (ColumnDef column : table.columns()) {
                    best = betterFuzzy(
                            best,
                            token,
                            column.aliases(),
                            table.name(),
                            table.name() + "." + column.name(),
                            true);
                }
            }
            if (best == null || best.distance() <= 0) {
                continue;
            }
            // Exact alias already handled by link(); only surface true near-misses.
            if (token.equals(best.alias().toLowerCase(Locale.ROOT))) {
                continue;
            }
            String key = token + "->" + best.alias() + "@" + best.table();
            if (!seen.add(key)) {
                continue;
            }
            out.add(new FuzzyCandidate(token, best.alias(), best.table(), best.label(), best.distance()));
        }
        return List.copyOf(out);
    }

    /** Preferred display name for a fuzzy table guess (first Chinese alias, else table name). */
    public String preferredAlias(String tableName) {
        if (tableName == null) {
            return null;
        }
        for (TableDef table : catalog.tables()) {
            if (!tableName.equals(table.name())) {
                continue;
            }
            if (table.aliases() != null) {
                for (String alias : table.aliases()) {
                    if (alias != null && !alias.isBlank() && !alias.equalsIgnoreCase(table.name())) {
                        // Prefer CJK label for confirm copy.
                        boolean cjk = alias.codePoints().anyMatch(cp ->
                                Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN);
                        if (cjk) {
                            return alias;
                        }
                    }
                }
                for (String alias : table.aliases()) {
                    if (alias != null && !alias.isBlank()) {
                        return alias;
                    }
                }
            }
            return table.name();
        }
        return tableName;
    }

    public record FuzzyCandidate(String token, String suggestedAlias, String table, String label, int distance) {
    }

    private static boolean isGrowthRateQuestion(String normalizedQuestion) {
        if (normalizedQuestion == null || normalizedQuestion.isBlank()) {
            return false;
        }
        for (String cue : List.of(
                "增长率", "同比", "环比", "增长了", "增长", "趋势",
                "growth rate", "yoy", "mom", "year-over-year")) {
            if (normalizedQuestion.contains(cue)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Tables that can support a rate over time: a temporal column plus a non-id numeric measure.
     * Chinook -> Invoice; AdventureWorks -> Sales.SalesOrderHeader / Purchasing.PurchaseOrderHeader.
     */
    private List<String> temporalMeasureTables() {
        List<String> found = new ArrayList<>();
        for (TableDef table : catalog.tables()) {
            if (supportsTimeSeriesMetric(table)) {
                found.add(table.name());
            }
        }
        return found;
    }

    private static boolean supportsTimeSeriesMetric(TableDef table) {
        if (table == null || table.columns() == null) {
            return false;
        }
        boolean temporal = false;
        boolean measure = false;
        for (ColumnDef column : table.columns()) {
            String type = column.dataType() == null ? "" : column.dataType().toUpperCase(Locale.ROOT);
            String name = column.name() == null ? "" : column.name().toUpperCase(Locale.ROOT);
            if (type.contains("DATE") || type.contains("TIME")) {
                temporal = true;
            }
            boolean idLike = name.equals("ID") || name.endsWith("ID") || name.endsWith("_ID");
            if (idLike) {
                continue;
            }
            if (type.contains("DECIMAL")
                    || type.contains("NUMERIC")
                    || type.contains("MONEY")
                    || type.contains("FLOAT")
                    || type.contains("DOUBLE")
                    || type.contains("REAL")) {
                measure = true;
            }
        }
        return temporal && measure;
    }

    /**
     * Adds catalog tables to an existing link and rebuilds the schema text.
     * Used when generated SQL names a column that lives on a direct neighbor.
     */
    public SchemaLink include(SchemaLink link, List<String> extraTables) {
        if (link == null || extraTables == null || extraTables.isEmpty()) {
            return link;
        }
        LinkedHashSet<String> selected = new LinkedHashSet<>(link.tables());
        List<String> reasons = new ArrayList<>(link.reasons());
        Set<String> known = new LinkedHashSet<>();
        for (TableDef table : catalog.tables()) {
            known.add(table.name());
        }
        for (String table : extraTables) {
            if (table != null && known.contains(table) && selected.add(table)) {
                reasons.add("字段补齐 -> " + table);
            }
        }
        return render(selected, reasons);
    }

    /**
     * Every catalog table. Used only when a request asks for the full schema in the prompt.
     */
    public SchemaLink full() {
        LinkedHashSet<String> selected = new LinkedHashSet<>();
        List<String> reasons = new ArrayList<>();
        for (TableDef table : catalog.tables()) {
            selected.add(table.name());
            reasons.add("全量 Schema -> " + table.name());
        }
        return render(selected, reasons);
    }

    private SchemaLink render(Set<String> selected, List<String> reasons) {
        List<String> columns = new ArrayList<>();
        StringBuilder schemaText = new StringBuilder();
        for (TableDef table : catalog.tables()) {
            if (!selected.contains(table.name())) {
                continue;
            }
            schemaText.append(table.name()).append(" — ").append(table.description()).append('\n');
            for (ColumnDef column : table.columns()) {
                columns.add(table.name() + "." + column.name());
                schemaText.append("- ")
                        .append(column.name())
                        .append(' ')
                        .append(column.dataType())
                        .append(' ')
                        .append(column.description())
                        .append('\n');
            }
            schemaText.append('\n');
        }
        schemaText.append("Relations:\n");
        for (RelationDef relation : catalog.relations()) {
            if (selected.contains(relation.fromTable()) && selected.contains(relation.toTable())) {
                schemaText.append(relation.fromTable()).append('.').append(relation.fromColumn())
                        .append(" = ")
                        .append(relation.toTable()).append('.').append(relation.toColumn())
                        .append('\n');
            }
        }
        return new SchemaLink(List.copyOf(selected), columns, reasons, schemaText.toString().trim());
    }

    private static void collect(
            String question, List<String> aliases, String table, String label, boolean column, List<Hit> hits) {
        if (aliases == null || question == null || table == null) {
            return;
        }
        for (String alias : aliases) {
            if (alias == null || alias.length() < 2) {
                continue;
            }
            String needle = alias.toLowerCase(Locale.ROOT);
            int from = 0;
            while (from < question.length()) {
                int found = question.indexOf(needle, from);
                if (found < 0) {
                    break;
                }
                hits.add(new Hit(found, found + needle.length(), table, alias, label, column));
                from = found + 1;
            }
        }
    }

    /**
     * A longer table alias that contains a shorter alias of another table wins
     * when the longer table does not also use that shorter word.
     * 「采购订单」 stays on the purchase header and does not also select 「订单」.
     * 「产品型号」 stays on ProductModel and does not also select 「产品」.
     * 「发票明细」 still selects Invoice, because the line table lists 「发票」 itself.
     * A column phrase such as 「负责客户的员工」 does not hide Employee.
     */
    private static List<Hit> uncovered(List<Hit> hits) {
        List<Hit> kept = new ArrayList<>();
        for (Hit hit : hits) {
            boolean covered = false;
            for (Hit other : hits) {
                if (other == hit || other.column() || other.table().equals(hit.table())) {
                    continue;
                }
                int span = hit.end() - hit.start();
                int otherSpan = other.end() - other.start();
                if (otherSpan <= span || other.start() > hit.start() || other.end() < hit.end()) {
                    continue;
                }
                String shorter = hit.alias().toLowerCase(Locale.ROOT);
                String longer = other.alias().toLowerCase(Locale.ROOT);
                if (longer.length() <= shorter.length()) {
                    continue;
                }
                boolean suffix = longer.endsWith(shorter);
                boolean accidentalPrefix = longer.startsWith(shorter) && !tableOwnsAlias(hits, other.table(), shorter);
                if (suffix || accidentalPrefix) {
                    covered = true;
                    break;
                }
            }
            if (!covered) {
                kept.add(hit);
            }
        }
        return kept;
    }

    private static boolean tableOwnsAlias(List<Hit> hits, String table, String alias) {
        for (Hit hit : hits) {
            if (!hit.column() && hit.table().equals(table) && hit.alias().equalsIgnoreCase(alias)) {
                return true;
            }
        }
        return false;
    }

    private record Hit(int start, int end, String table, String alias, String label, boolean column) {
    }


    public static boolean looksLikeSchemaQuery(String normalizedQuestion) {
        if (normalizedQuestion == null || normalizedQuestion.isBlank()) {
            return false;
        }
        for (String cue : List.of(
                "多少", "几个", "几位", "几首", "几张", "几条", "几种", "几支",
                "一共", "总共", "总数", "数量", "统计", "列出", "有哪些", "哪些",
                "叫什么", "是什么", "排名", "最高", "最低", "最大", "最小",
                "count", "how many", "list", "total", "sum", "average")) {
            if (normalizedQuestion.contains(cue)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Fuzzy-match question tokens against catalog aliases (edit distance).
     * Covers near-misses such as 艺术生≈艺术家 without hardcoding each typo.
     */
    private List<Hit> fuzzyHits(String question) {
        List<Hit> hits = new ArrayList<>();
        if (question == null || question.isBlank()) {
            return hits;
        }
        List<String> tokens = tokenize(question);
        for (String token : tokens) {
            if (token.length() < 2 || isStopToken(token)) {
                continue;
            }
            Candidate best = null;
            for (TableDef table : catalog.tables()) {
                best = betterFuzzy(best, token, table.aliases(), table.name(), table.name(), false);
                if (table.name() != null && table.name().length() >= 2) {
                    best = betterFuzzy(best, token, List.of(table.name()), table.name(), table.name(), false);
                }
                for (ColumnDef column : table.columns()) {
                    best = betterFuzzy(
                            best,
                            token,
                            column.aliases(),
                            table.name(),
                            table.name() + "." + column.name(),
                            true);
                }
            }
            if (best != null) {
                int at = question.indexOf(token);
                if (at < 0) {
                    at = 0;
                }
                hits.add(new Hit(at, at + token.length(), best.table(), token, best.label(), best.column()));
            }
        }
        return hits;
    }

    private static Candidate betterFuzzy(
            Candidate current,
            String token,
            List<String> aliases,
            String table,
            String label,
            boolean column) {
        if (aliases == null || table == null) {
                return current;
        }
        Candidate best = current;
        for (String alias : aliases) {
            if (alias == null || alias.length() < 2) {
                continue;
            }
            String needle = alias.toLowerCase(Locale.ROOT);
            if (!fuzzyAccept(token, needle)) {
                continue;
            }
            int distance = levenshtein(token, needle);
            if (best == null
                    || distance < best.distance()
                    || (distance == best.distance() && needle.length() > best.alias().length())) {
                best = new Candidate(table, alias, label, column, distance);
            }
        }
        return best;
    }

    private static boolean fuzzyAccept(String token, String alias) {
        if (token.equals(alias)) {
            return true;
        }
        int distance = levenshtein(token, alias);
        int maxLen = Math.max(token.length(), alias.length());
        int minLen = Math.min(token.length(), alias.length());
        if (maxLen <= 2) {
            return distance == 0;
        }
        if (maxLen == 3) {
            return distance <= 1 && minLen >= 2;
        }
        if (maxLen <= 5) {
            return distance <= 1;
        }
        return distance <= 2 && distance * 3 <= maxLen;
    }

    private static List<String> tokenize(String question) {
        LinkedHashSet<String> tokens = new LinkedHashSet<>();
        StringBuilder cjk = new StringBuilder();
        StringBuilder latin = new StringBuilder();
        for (int i = 0; i < question.length(); ) {
            int cp = question.codePointAt(i);
            if (isCjk(cp)) {
                flushLatin(latin, tokens);
                cjk.appendCodePoint(cp);
            } else if (Character.isLetterOrDigit(cp)) {
                flushCjk(cjk, tokens);
                latin.appendCodePoint(Character.toLowerCase(cp));
            } else {
                flushCjk(cjk, tokens);
                flushLatin(latin, tokens);
            }
            i += Character.charCount(cp);
        }
        flushCjk(cjk, tokens);
        flushLatin(latin, tokens);
        return List.copyOf(tokens);
    }

    private static void flushCjk(StringBuilder cjk, Set<String> tokens) {
        if (cjk.length() >= 2) {
            String block = cjk.toString();
            tokens.add(block);
            for (int len = 2; len <= Math.min(4, block.length()); len++) {
                for (int i = 0; i + len <= block.length(); i++) {
                    tokens.add(block.substring(i, i + len));
                }
            }
        }
        cjk.setLength(0);
    }

    private static void flushLatin(StringBuilder latin, Set<String> tokens) {
        if (latin.length() >= 3) {
            tokens.add(latin.toString().toLowerCase(Locale.ROOT));
        }
        latin.setLength(0);
    }

    private static boolean isCjk(int codePoint) {
        Character.UnicodeScript script = Character.UnicodeScript.of(codePoint);
        return script == Character.UnicodeScript.HAN
                || script == Character.UnicodeScript.HIRAGANA
                || script == Character.UnicodeScript.KATAKANA;
    }

    private static boolean isStopToken(String token) {
        return Set.of(
                "多少", "有多", "几个", "几位", "几首", "几张", "几条", "几种", "几支",
                "一共", "总共", "总数", "数量", "统计", "列出", "有哪", "哪些", "什么",
                "怎么", "如何", "今天", "天气", "这个", "那个", "一个", "一位", "一首",
                "一张", "一条", "一种", "一支", "他们", "她们", "它们", "我们", "你们",
                "的是", "还有", "可以", "需要", "进行", "相关", "关于",
                "the", "and", "for", "how", "many", "what", "which", "list", "total"
        ).contains(token);
    }

    private static int levenshtein(String left, String right) {
        if (left.equals(right)) {
            return 0;
        }
        int n = left.length();
        int m = right.length();
        if (n == 0) {
            return m;
        }
        if (m == 0) {
            return n;
        }
        int[] prev = new int[m + 1];
        int[] curr = new int[m + 1];
        for (int j = 0; j <= m; j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= n; i++) {
            curr[0] = i;
            char a = left.charAt(i - 1);
            for (int j = 1; j <= m; j++) {
                int cost = a == right.charAt(j - 1) ? 0 : 1;
                curr[j] = Math.min(Math.min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] swap = prev;
            prev = curr;
            curr = swap;
        }
        return prev[m];
    }

    private record Candidate(String table, String alias, String label, boolean column, int distance) {
    }

    private List<String> shortestPath(String start, String end) {
        if (start.equals(end)) {
            return List.of(start);
        }
        Map<String, List<String>> graph = new LinkedHashMap<>();
        for (RelationDef relation : catalog.relations()) {
            graph.computeIfAbsent(relation.fromTable(), key -> new ArrayList<>()).add(relation.toTable());
            graph.computeIfAbsent(relation.toTable(), key -> new ArrayList<>()).add(relation.fromTable());
        }
        Queue<String> queue = new ArrayDeque<>();
        Map<String, String> previous = new LinkedHashMap<>();
        queue.add(start);
        previous.put(start, null);
        while (!queue.isEmpty()) {
            String current = queue.remove();
            for (String next : graph.getOrDefault(current, List.of())) {
                if (previous.containsKey(next)) {
                    continue;
                }
                previous.put(next, current);
                if (next.equals(end)) {
                    List<String> path = new ArrayList<>();
                    String node = end;
                    while (node != null) {
                        path.add(0, node);
                        node = previous.get(node);
                    }
                    return path;
                }
                queue.add(next);
            }
        }
        return List.of(start);
    }
}

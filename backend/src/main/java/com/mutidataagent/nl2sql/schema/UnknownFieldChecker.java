package com.mutidataagent.nl2sql.schema;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rejects a question when it asks for an attribute that the linked schema does not contain.
 */
public class UnknownFieldChecker {

    private static final Pattern ATTRIBUTE = Pattern.compile(
            "([\\u4e00-\\u9fa5A-Za-z0-9]{1,12})的([\\u4e00-\\u9fa5A-Za-z]{1,8})是什么");

    private static final Pattern UNLINKED_CONCEPT = Pattern.compile("(删除操作|删除标记|更新操作|更新标记)");

    /**
     * A count of delete or update operations has no table in this catalog.
     * Say which concept is missing instead of claiming that no table could be linked.
     */
    public String missingUnlinkedConcept(String question) {
        if (question == null || question.isBlank()) {
            return null;
        }
        if (!question.contains("统计") && !question.contains("查询") && !question.contains("多少")
                && !question.contains("次数")) {
            return null;
        }
        Matcher concept = UNLINKED_CONCEPT.matcher(question);
        if (!concept.find()) {
            return null;
        }
        return "当前数据库中没有找到“" + concept.group() + "”对应的字段，无法回答该问题。";
    }

    public String missingFieldMessage(String question, SchemaLink link, SchemaCatalog catalog) {
        if (question == null || link == null || link.tables().isEmpty()) {
            return null;
        }
        Matcher matcher = ATTRIBUTE.matcher(question);
        while (matcher.find()) {
            String subject = matcher.group(1);
            String field = matcher.group(2);
            if ("趋势".equals(field) && definesGrowth(question)) {
                continue;
            }
            // 「最高的国家及金额是什么」是在问排名，不是一个叫「国家及金额」的列。
            if (field.contains("及") || field.contains("和") || field.contains("与") || field.contains("以及")) {
                continue;
            }
            if (subject.contains("最高") || subject.contains("最低") || subject.contains("最多") || subject.contains("最少")) {
                continue;
            }
            if (!covered(field, link, catalog)) {
                return "当前数据库中没有找到“" + subject + field + "”对应的字段，无法回答该问题。";
            }
        }
        return null;
    }

    /** A later clause already says how to compute the change, so「趋势」is not a column name. */
    private boolean definesGrowth(String question) {
        boolean measure = question.contains("增长率") || question.contains("同比") || question.contains("环比");
        boolean base = question.contains("总额") || question.contains("发票") || question.contains("数量");
        return measure && base;
    }

    private boolean covered(String field, SchemaLink link, SchemaCatalog catalog) {
        String needle = field.toLowerCase(java.util.Locale.ROOT);
        for (TableDef table : catalog.tables()) {
            if (!link.tables().contains(table.name())) {
                continue;
            }
            for (ColumnDef column : table.columns()) {
                if (contains(column.name(), needle) || contains(column.description(), needle)) {
                    return true;
                }
                if (column.aliases() == null) {
                    continue;
                }
                for (String alias : column.aliases()) {
                    if (contains(alias, needle) || (alias != null && needle.contains(alias.toLowerCase(java.util.Locale.ROOT)) && alias.length() >= 2)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean contains(String text, String needle) {
        return text != null && text.toLowerCase(java.util.Locale.ROOT).contains(needle);
    }
}

package com.mutidataagent.rag.chunk;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 章节路径解析器（整改方案 §7.4）。
 *
 * <p>维护一个跨页复用的章节栈，把标题候选映射为层级路径，覆盖：</p>
 * <ul>
 *   <li>十进制编号 1 / 1.2 / 1.2.3（带点编号按编号前缀取父级）</li>
 *   <li>中文编号 一、（一）1. 与 第N章/节/条</li>
 *   <li>英文章节 Article I / Section 2 等</li>
 *   <li>Word Heading 1–6（由元数据显式给出层级）</li>
 *   <li>编号跳级（父级缺失时，十进制标题独立成段）</li>
 * </ul>
 */
public final class HeadingPathResolver {

    private static final Pattern TOC = Pattern.compile("…{2,}|\\.{5,}");
    private static final Pattern DOTTED_DECIMAL = Pattern.compile("\\d+(?:\\.\\d+)+");
    private static final Pattern DECIMAL_TOKEN = Pattern.compile("\\d+(?:\\.\\d+)*");

    private final List<Entry> levelStack = new ArrayList<>();
    private final Map<String, String> decimalPaths = new LinkedHashMap<>();

    private record Entry(int level, String path) {
    }

    private record Infer(int level, boolean useDecimalParent) {
    }

    public static int decimalLevel(String token) {
        return (int) token.chars().filter(c -> c == '.').count() + 1;
    }

    public static int cnLevel(String token) {
        if (token.endsWith("、")) {
            return 1;
        }
        if (token.startsWith("（")) {
            return 2;
        }
        if (token.startsWith("第")) {
            if (token.endsWith("章") || token.endsWith("篇") || token.endsWith("编") || token.endsWith("部分")) {
                return 1;
            }
            if (token.endsWith("节")) {
                return 2;
            }
            if (token.endsWith("条")) {
                return 3;
            }
        }
        return 1;
    }

    public static int legalLevel(String keyword) {
        return switch (keyword.toLowerCase()) {
            case "article", "chapter", "part" -> 1;
            case "section" -> 2;
            case "clause", "rule" -> 3;
            default -> 1;
        };
    }

    /** Word 样式名（Heading1/标题1/Title）到层级，未知返回 0。 */
    public static int wordHeadingLevel(String wordHeading) {
        if (wordHeading == null) {
            return 0;
        }
        Matcher m = Pattern.compile("(?i)heading\\s*([1-6])").matcher(wordHeading);
        if (m.find()) {
            return Integer.parseInt(m.group(1));
        }
        m = Pattern.compile("标题\\s*([1-6])").matcher(wordHeading);
        if (m.find()) {
            return Integer.parseInt(m.group(1));
        }
        if (wordHeading.equalsIgnoreCase("title")) {
            return 1;
        }
        return 0;
    }

    /** 目录点线行不作为标题。 */
    public static boolean isTocLine(String text) {
        return text != null && TOC.matcher(text).find();
    }

    /**
     * 推进一个标题，返回其完整路径。
     *
     * @param label     标题文本（不含正文）
     * @param numbering 前导编号 token，可为 null
     * @param level     显式层级（Word 样式/大纲级别），0 表示按编号推测
     */
    public String advance(String label, String numbering, int level) {
        Infer infer = level > 0
                ? new Infer(clamp(level), numbering != null && DOTTED_DECIMAL.matcher(numbering).matches())
                : inferLevel(numbering);
        String parent = parentOf(numbering, infer.level(), infer.useDecimalParent());
        String path = parent == null ? label : parent + " / " + label;
        while (!levelStack.isEmpty() && levelStack.get(levelStack.size() - 1).level >= infer.level()) {
            levelStack.remove(levelStack.size() - 1);
        }
        levelStack.add(new Entry(infer.level(), path));
        if (numbering != null && DECIMAL_TOKEN.matcher(numbering).matches()) {
            decimalPaths.put(numbering, path);
        }
        return path;
    }

    private Infer inferLevel(String numbering) {
        if (numbering == null) {
            return new Infer(1, false);
        }
        if (DOTTED_DECIMAL.matcher(numbering).matches()) {
            return new Infer(decimalLevel(numbering), true);
        }
        if (numbering.matches("\\d+")) {
            // 中文“一、（一）1.”中的“1.”：栈顶为二级中文标题时按三级处理。
            return topIsChineseLevel2() ? new Infer(3, false) : new Infer(1, false);
        }
        if (numbering.startsWith("第") || numbering.endsWith("、") || numbering.startsWith("（")) {
            return new Infer(cnLevel(numbering), false);
        }
        if (numbering.contains(" ")) {
            return new Infer(legalLevel(numbering.substring(0, numbering.indexOf(' '))), false);
        }
        return new Infer(1, false);
    }

    private boolean topIsChineseLevel2() {
        if (levelStack.isEmpty()) {
            return false;
        }
        Entry top = levelStack.get(levelStack.size() - 1);
        return top.level() == 2 && top.path().contains("（");
    }

    private String parentOf(String numbering, int level, boolean useDecimalParent) {
        if (useDecimalParent && numbering != null) {
            String parent = dottedParent(numbering);
            return parent == null ? null : decimalPaths.get(parent);
        }
        for (int i = levelStack.size() - 1; i >= 0; i--) {
            if (levelStack.get(i).level() < level) {
                return levelStack.get(i).path();
            }
        }
        return null;
    }

    private static String dottedParent(String numbering) {
        int dot = numbering.lastIndexOf('.');
        return dot < 0 ? null : numbering.substring(0, dot);
    }

    private static int clamp(int level) {
        return Math.max(1, Math.min(6, level));
    }
}
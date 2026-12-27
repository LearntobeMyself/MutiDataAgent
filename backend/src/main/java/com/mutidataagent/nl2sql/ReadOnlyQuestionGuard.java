package com.mutidataagent.nl2sql;

import java.util.regex.Pattern;

/**
 * Rejects questions that ask to change database state before the LLM runs.
 * SqlGuard still checks the SQL itself. This only catches write intent in the question.
 */
public class ReadOnlyQuestionGuard {

    public static final String MESSAGE = "当前问数系统仅支持只读查询，不支持删除、修改或写入数据库。";

    private static final Pattern ENGLISH_WRITE = Pattern.compile(
            "\\b(UPDATE|DELETE|DROP|ALTER|TRUNCATE|INSERT|GRANT|REVOKE|RENAME|MERGE|EXECUTE)\\b"
                    + "|\\bCREATE\\s+(?:TABLE|INDEX|DATABASE|SCHEMA|VIEW|SEQUENCE|USER|ROLE|UNIQUE|OR)\\b"
                    + "|\\bREPLACE\\s+INTO\\b"
                    + "|\\bCALL\\s+[A-Za-z_]",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern CHINESE_WRITE = Pattern.compile(
            "(?<!查询|统计)删除(?!操作|标记|次数)|删掉|清空|插入|删除表|修改表|"
                    + "(?<!查询)(?:清掉|清除|抹掉|抹去|删光|干掉|销掉)|"
                    + "(?<!查询)(?:作废|作廢|废弃|廢棄)(?!的)|废掉|廢棄掉|废弃掉|(?<!查询)(?:注销|註銷)|"
                    + "合并掉|合併掉|合并进|重命名|重新命名|改名为|改名成|覆盖掉|覆盖成|替换成|替換掉|"
                    + "把(?!年份|年度|条件|过滤|国家).{0,24}改成|"
                    + "改成.{0,12}(名字|名称|金额|記錄|记录|数据)|"
                    + "改为.{0,12}(名字|名称|金额|記錄|记录|数据)|改掉|"
                    + "请(删除|更新|修改|插入|清空)|"
                    + "修改.{0,16}金额|更新.{0,16}金额|(?<!查询)删除.{0,16}金额|插入.{0,16}金额|清空.{0,16}金额|"
                    + "修改(所有|全部|数据|表|记录|名字)|把.{0,24}修改|"
                    + "更新(所有|全部|数据|表|记录|为|成)|把.{0,24}更新|"
                    + "新增(一条|一个|数据|记录|艺术家|专辑|歌曲)|请新增");

    private static final Pattern FILE_EXPORT = Pattern.compile(
            "导出|導出|导出到|写入文件|寫入文件|(?i)\\bINTO\\s+(?:OUTFILE|DUMPFILE)\\b|/tmp/|\\.csv\\b");

    private static final Pattern FILTERED_WRITE_WORD = Pattern.compile(
            "(?i)(?:带|包含|含有|含|里有|中有|叫做|名为|叫|named|containing|with|like)\\s*[\"'“”‘’]*\\s*"
                    + "(drop|delete|update|insert|alter|truncate|create|grant|revoke|rename|merge|replace|execute|call)\\b");

    public boolean rejects(String question) {
        if (question == null || question.isBlank()) {
            return false;
        }
        String text = question.trim();
        String withoutFilters = FILTERED_WRITE_WORD.matcher(text).replaceAll(" ");
        return ENGLISH_WRITE.matcher(withoutFilters).find()
                || CHINESE_WRITE.matcher(text).find()
                || FILE_EXPORT.matcher(text).find();
    }
}

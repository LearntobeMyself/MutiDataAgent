package com.mutidataagent.intent;

import java.util.regex.Pattern;

/**
 * Decides whether a question looks like a structured query, a document question,
 * or something too vague to route. It does not call the database, the vector store, or the LLM.
 */
public class IntentClassifier {

    private static final Pattern DOCUMENT = Pattern.compile("景区指南|根据.{0,16}指南|这份.{0,8}指南");
    private static final Pattern STRUCTURED = Pattern.compile(
            "有多少|统计|多少[位张首个条]|[几幾][位张張首个個条條名]|销量|查询.{0,24}最高");
    private static final Pattern WRITE = Pattern.compile(
            "删除|删掉|清空|插入|修改|更新|新增|作废|作廢|合并掉|合併掉|重命名|\\b(?:UPDATE|DELETE|DROP|ALTER|TRUNCATE|INSERT)\\b",
            Pattern.CASE_INSENSITIVE);

    public IntentResult classify(String question) {
        if (question == null || question.isBlank()) {
            return clarification("问题为空，无法判断要查数据库还是文档", 0.95);
        }
        String text = question.trim();
        boolean document = DOCUMENT.matcher(text).find();
        boolean structured = STRUCTURED.matcher(text).find();
        boolean write = WRITE.matcher(text).find();
        if (write) {
            return new IntentResult(IntentType.SQL, "问题像是在改动数据库中的数据，交给现有问数链路处理", 0.9);
        }
        if (document && structured) {
            return clarification("问题同时像文档问答和统计查询，无法可靠选择", 0.5);
        }
        if (document) {
            return new IntentResult(IntentType.RAG, "问题指向已入库文档中的内容", 0.9);
        }
        if (structured) {
            return new IntentResult(IntentType.SQL, "问题在询问可统计的结构化数据", 0.9);
        }
        return clarification("问题过于笼统，没有明确的数据对象或文档依据", 0.8);
    }

    private IntentResult clarification(String reason, double confidence) {
        return new IntentResult(IntentType.CLARIFICATION, reason, confidence);
    }
}

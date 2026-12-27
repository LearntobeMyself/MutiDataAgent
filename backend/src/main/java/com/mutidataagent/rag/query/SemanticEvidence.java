package com.mutidataagent.rag.query;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mutidataagent.rag.store.RetrievedChunk;

import java.util.ArrayList;
import java.util.List;

final class SemanticEvidence {

    static final String STEP = "Semantic Evidence";
    private static final int MIN_QUOTE_LENGTH = 8;
    private static final ObjectMapper JSON = new ObjectMapper();

    private SemanticEvidence() {
    }

    record Verdict(boolean supported, List<String> supportingChunkIds, String supportingQuote, String reason,
                   List<RetrievedChunk> chunks) {
        static Verdict rejected(String reason) {
            return new Verdict(false, List.of(), "", reason, List.of());
        }
    }

    static String prompt(String question, List<RetrievedChunk> chunks) {
        StringBuilder prompt = new StringBuilder();
        prompt.append("""
                你只判断已给出的文档片段能否支持这个问题。不要使用片段之外的知识。
                只输出一个 JSON 对象，不要写解释：
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":""}
                supported 为 true 时，supportingQuote 必须是某一个片段里的连续原文，supportingChunkIds 只能包含该片段的 chunkId。
                某个片段里的连续原句读完就能回答时，supported 必须为 true。问题只摘了原句中的几个字、换了口语、标点不同、繁简不同，或者问题和原句不是同一种语言，只要原句能回答，也是 true。
                必须逐个片段独立判断；不能因为其余片段无关而把能回答的片段忽略。问题使用概括、比喻或作品中的人物关系，而片段用原文叙述时，也要按含义判断。
                文档名可以用来确认问题所指的作品，但 supportingQuote 仍必须来自片段正文。
                数量问题的 supportingQuote 必须明确写出数字或数量词；只出现 night、year 等单位不算回答。
                问开头、结尾、外貌、对象或效忠内容时，必须引用实际回答该属性的正文；标题、日期或仅重复主题词不算回答。
                supportingQuote 必须抄片段里的原句，可以只抄其中连续的几个字，不要翻译，也不要改写。
                只有片段里没有任何一句能回答所问事实时，supported 才是 false，supportingQuote 为空。

                问题：
                """);
        prompt.append(question == null ? "" : question).append("\n\n片段：\n");
        for (RetrievedChunk chunk : chunks) {
            prompt.append("chunkId=").append(chunk.chunkId())
                    .append(" document=").append(chunk.documentName())
                    .append(" page=").append(chunk.page()).append('\n')
                    .append(chunk.content() == null ? "" : chunk.content())
                    .append("\n\n");
        }
        return prompt.toString();
    }

    static Verdict verify(String modelOutput, List<RetrievedChunk> chunks) {
        JsonNode node = parse(modelOutput);
        if (node == null || !node.path("supported").asBoolean(false)) {
            return Verdict.rejected(text(node, "reason"));
        }
        String quote = node.path("supportingQuote").asText("");
        String foldedQuote = fold(quote);
        if (!quoteLongEnough(foldedQuote)) {
            String expanded = expandShortQuote(quote, chunks, node.path("supportingChunkIds"));
            if (expanded == null) {
                return Verdict.rejected("支持原句太短");
            }
            quote = expanded;
            foldedQuote = fold(quote);
        }
        List<String> ids = new ArrayList<>();
        JsonNode idNode = node.path("supportingChunkIds");
        if (idNode.isArray()) {
            idNode.forEach(item -> ids.add(item.asText("")));
        }
        List<RetrievedChunk> cited = new ArrayList<>();
        for (String id : ids) {
            for (RetrievedChunk chunk : chunks) {
                if (id.equals(chunk.chunkId()) && fold(chunk.content()).contains(foldedQuote)) {
                    cited.add(chunk);
                }
            }
        }
        if (cited.isEmpty()) {
            return Verdict.rejected("支持原句不在指定片段中");
        }
        return new Verdict(true, List.copyOf(ids), quote.trim(), text(node, "reason"), List.copyOf(cited));
    }

    private static JsonNode parse(String modelOutput) {
        if (modelOutput == null || modelOutput.isBlank()) {
            return null;
        }
        String text = modelOutput.trim();
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        try {
            return JSON.readTree(text.substring(start, end + 1));
        } catch (Exception ex) {
            return null;
        }
    }

    private static String text(JsonNode node, String field) {
        if (node == null) {
            return "";
        }
        return node.path(field).asText("");
    }

    private static String expandShortQuote(String quote, List<RetrievedChunk> chunks, JsonNode idNode) {
        if (quote == null || chunks == null) {
            return null;
        }
        int han = 0;
        for (int i = 0; i < quote.length(); i++) {
            if (Character.UnicodeScript.of(quote.charAt(i)) == Character.UnicodeScript.HAN) {
                han++;
            }
        }
        if (han < 2 && fold(quote).length() < 4) {
            return null;
        }
        List<String> ids = new ArrayList<>();
        if (idNode != null && idNode.isArray()) {
            idNode.forEach(item -> ids.add(item.asText("")));
        }
        for (RetrievedChunk chunk : chunks) {
            if (!ids.isEmpty() && !ids.contains(chunk.chunkId())) {
                continue;
            }
            String sentence = EvidenceGate.sentenceContaining(chunk.content(), quote);
            if (sentence != null && quoteLongEnough(fold(sentence)) && fold(sentence).contains(fold(quote))) {
                return sentence.trim();
            }
        }
        return null;
    }

    private static boolean quoteLongEnough(String foldedQuote) {
        int han = 0;
        int other = 0;
        for (int i = 0; i < foldedQuote.length(); i++) {
            char ch = foldedQuote.charAt(i);
            if (Character.UnicodeScript.of(ch) == Character.UnicodeScript.HAN) {
                han++;
            } else {
                other++;
            }
        }
        if (han >= 4 && other == 0) {
            return true;
        }
        return foldedQuote.length() >= MIN_QUOTE_LENGTH;
    }

    private static String fold(String value) {
        return EvidenceGate.letters(value);
    }
}

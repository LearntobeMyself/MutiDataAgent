package com.mutidataagent.nl2sql;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Rewrites business words, typos, traditional characters, and mixed-language names
 * before schema linking. The rules live outside the schema catalog and the SQL prompt.
 */
@Component
public class QuestionRewriter {

    /** Kinds that must not silently rewrite — ask the user to confirm the guess. */
    private static final java.util.Set<String> CONFIRM_KINDS = java.util.Set.of(
            "近音错别字", "英文错拼");

    private final List<Rule> rules;
    private final Map<Integer, Integer> traditionalChars;

    public QuestionRewriter() {
        this(load().rules(), loadChars());
    }

    QuestionRewriter(List<Rule> rules) {
        this(rules, Map.of());
    }

    QuestionRewriter(List<Rule> rules, Map<Integer, Integer> traditionalChars) {
        this.rules = rules.stream()
                .sorted(Comparator.comparingInt((Rule rule) -> rule.from().length()).reversed())
                .toList();
        this.traditionalChars = traditionalChars;
    }

    public QuestionRewrite rewrite(String question) {
        if (question == null || question.isBlank()) {
            return new QuestionRewrite(question, question, List.of());
        }
        List<String> replacements = new ArrayList<>();
        String normalized = normalizeWidth(question);
        if (!normalized.equals(question)) {
            replacements.add("normalize -> width");
        }
        StringBuilder rewritten = new StringBuilder();
        int index = 0;
        while (index < normalized.length()) {
            Rule hit = match(normalized, index);
            if (hit == null) {
                rewritten.append(normalized.charAt(index));
                index++;
                continue;
            }
            // Near-homophone / English misspellings: keep original; AskService asks to confirm.
            if (hit.needsConfirm()) {
                rewritten.append(normalized.charAt(index));
                index++;
                continue;
            }
            rewritten.append(hit.to());
            replacements.add(hit.from() + " -> " + hit.to());
            index += hit.from().length();
        }
        String afterWords = rewritten.toString();
        String afterChars = normalizeTraditional(afterWords);
        if (!afterChars.equals(afterWords)) {
            replacements.add("normalize -> 简繁");
        }
        return new QuestionRewrite(question, afterChars, List.copyOf(replacements));
    }

    private static String normalizeWidth(String question) {
        StringBuilder out = new StringBuilder(question.length());
        for (int index = 0; index < question.length(); ) {
            int codePoint = question.codePointAt(index);
            if (codePoint == 0x3000) {
                out.append(' ');
            } else if (codePoint >= 0xFF10 && codePoint <= 0xFF19) {
                out.append((char) ('0' + (codePoint - 0xFF10)));
            } else if (codePoint >= 0xFF21 && codePoint <= 0xFF3A) {
                out.append((char) ('A' + (codePoint - 0xFF21)));
            } else if (codePoint >= 0xFF41 && codePoint <= 0xFF5A) {
                out.append((char) ('a' + (codePoint - 0xFF41)));
            } else {
                out.appendCodePoint(codePoint);
            }
            index += Character.charCount(codePoint);
        }
        return out.toString();
    }

    private String normalizeTraditional(String question) {
        if (traditionalChars.isEmpty()) {
            return question;
        }
        StringBuilder out = new StringBuilder(question.length());
        for (int index = 0; index < question.length(); ) {
            int codePoint = question.codePointAt(index);
            out.appendCodePoint(traditionalChars.getOrDefault(codePoint, codePoint));
            index += Character.charCount(codePoint);
        }
        return out.toString();
    }


    /**
     * Finds curated near-homophone / English-misspelling rules that match the question
     * without applying them. Used to ask "did you mean X?" before linking.
     */
    public List<ConfirmHit> confirmHits(String question) {
        if (question == null || question.isBlank()) {
            return List.of();
        }
        String normalized = normalizeWidth(question);
        List<ConfirmHit> hits = new ArrayList<>();
        java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
        int index = 0;
        while (index < normalized.length()) {
            Rule hit = matchConfirm(normalized, index);
            if (hit == null) {
                index++;
                continue;
            }
            String key = hit.from() + "->" + hit.to();
            if (seen.add(key)) {
                hits.add(new ConfirmHit(hit.from(), hit.to(), hit.kind()));
            }
            index += Math.max(1, hit.from().length());
        }
        return List.copyOf(hits);
    }

    private Rule matchConfirm(String question, int index) {
        for (Rule rule : rules) {
            if (!rule.needsConfirm()) {
                continue;
            }
            if (index + rule.from().length() > question.length()) {
                continue;
            }
            if (!question.regionMatches(true, index, rule.from(), 0, rule.from().length())) {
                continue;
            }
            return rule;
        }
        return null;
    }

    private Rule match(String question, int index) {
        for (Rule rule : rules) {
            if (index + rule.from().length() > question.length()) {
                continue;
            }
            if (!question.regionMatches(true, index, rule.from(), 0, rule.from().length())) {
                continue;
            }
            if (question.regionMatches(true, index, rule.to(), 0, rule.to().length())) {
                continue;
            }
            return rule;
        }
        return null;
    }

    private static Lexicon load() {
        try (InputStream input = QuestionRewriter.class.getResourceAsStream("/schema/business-words.json")) {
            if (input == null) {
                throw new IllegalStateException("Missing classpath resource /schema/business-words.json");
            }
            return new ObjectMapper().readValue(input, Lexicon.class);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load business words", ex);
        }
    }

    private static Map<Integer, Integer> loadChars() {
        try (InputStream input = QuestionRewriter.class.getResourceAsStream("/schema/traditional-chars.json")) {
            if (input == null) {
                throw new IllegalStateException("Missing classpath resource /schema/traditional-chars.json");
            }
            Map<String, String> raw = new ObjectMapper().readValue(input, new TypeReference<Map<String, String>>() {});
            Map<Integer, Integer> mapped = new LinkedHashMap<>();
            for (Map.Entry<String, String> entry : raw.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null || entry.getKey().isEmpty() || entry.getValue().isEmpty()) {
                    continue;
                }
                mapped.put(entry.getKey().codePointAt(0), entry.getValue().codePointAt(0));
            }
            return Map.copyOf(mapped);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load traditional characters", ex);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Lexicon(List<Rule> rules) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Rule(String from, String to, String kind) {
        Rule {
            if (kind == null) {
                kind = "";
            }
        }

        boolean needsConfirm() {
            return CONFIRM_KINDS.contains(kind);
        }
    }

    /** Near-homophone / English misspelling that must be confirmed before rewrite. */
    public record ConfirmHit(String from, String to, String kind) {
    }
}


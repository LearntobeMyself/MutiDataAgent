package com.mutidataagent.rag.query;

import com.mutidataagent.rag.store.RetrievedChunk;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Reads assignments in retrieved text and evaluates one named formula.
 * Names may be Chinese. Only addition, subtraction, multiplication, division,
 * and parentheses are accepted.
 * This is not layout-formula OCR. A displayed equation, fraction, radical,
 * or superscript is not recognized or calculated here.
 */
public final class FormulaCalculator {

    private static final Pattern ASSIGNMENT = Pattern.compile(
            "([\\p{IsHan}A-Za-z_][\\p{IsHan}A-Za-z0-9_]*)\\s*[=＝]\\s*");
    private static final Pattern NUMBER = Pattern.compile("-?\\d+(?:\\.\\d+)?");

    private FormulaCalculator() {
    }

    public record Calculation(String name, String expression, Map<String, BigDecimal> parameters, BigDecimal value) {

        public String plainValue() {
            BigDecimal plain = value.stripTrailingZeros();
            if (plain.scale() < 0) {
                plain = plain.setScale(0);
            }
            return plain.toPlainString();
        }
    }

    /**
     * Evaluates the formula named by the question only when the formula and all
     * of its parameters live in one scope: the same documentId (which is the
     * version boundary in this system) and the same section. Mixing same-named
     * variables across documents must not yield a number, so each scope is
     * evaluated in isolation and only a fully resolvable formula is returned.
     */
    public static Optional<Calculation> calculate(String question, List<RetrievedChunk> chunks) {
        if (question == null || question.isBlank() || chunks == null || chunks.isEmpty()) {
            return Optional.empty();
        }
        Map<String, List<RetrievedChunk>> scopes = new LinkedHashMap<>();
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null || chunk.content().isBlank()) {
                continue;
            }
            scopes.computeIfAbsent(scopeKey(chunk), ignored -> new ArrayList<>()).add(chunk);
        }
        for (List<RetrievedChunk> scoped : scopes.values()) {
            String text = scoped.stream().map(RetrievedChunk::content).collect(Collectors.joining("\n"));
            Optional<Calculation> calculation = calculate(question, text);
            if (calculation.isPresent()) {
                return calculation;
            }
        }
        return Optional.empty();
    }

    private static String scopeKey(RetrievedChunk chunk) {
        String documentId = chunk.documentId() == null ? "" : chunk.documentId();
        String section = chunk.section() == null || chunk.section().isBlank() ? "" : chunk.section();
        return documentId + '\u0000' + section;
    }

    public static Optional<Calculation> calculate(String question, String text) {
        if (question == null || question.isBlank() || text == null || text.isBlank()) {
            return Optional.empty();
        }
        List<Assignment> assignments = assignments(text);
        for (Assignment assignment : assignments) {
            if (!question.contains(assignment.name()) || isNumber(assignment.expression())) {
                continue;
            }
            Map<String, BigDecimal> parameters = new LinkedHashMap<>();
            try {
                BigDecimal value = new Parser(assignment.expression(), assignments, parameters).parse();
                return Optional.of(new Calculation(
                        assignment.name(),
                        assignment.expression(),
                        Map.copyOf(parameters),
                        value));
            } catch (RuntimeException ignored) {
                // This assignment is not a complete formula. Try the next name mentioned by the question.
            }
        }
        return Optional.empty();
    }

    private static List<Assignment> assignments(String text) {
        Matcher matcher = ASSIGNMENT.matcher(text);
        List<Integer> starts = new ArrayList<>();
        List<Integer> valueStarts = new ArrayList<>();
        List<String> names = new ArrayList<>();
        while (matcher.find()) {
            starts.add(matcher.start());
            valueStarts.add(matcher.end());
            names.add(matcher.group(1));
        }
        List<Assignment> assignments = new ArrayList<>();
        for (int index = 0; index < names.size(); index++) {
            int end = index + 1 < starts.size() ? starts.get(index + 1) : text.length();
            int sentence = text.indexOf('。', valueStarts.get(index));
            int lineBreak = text.indexOf('\n', valueStarts.get(index));
            if (sentence >= 0 && sentence < end) {
                end = sentence;
            }
            if (lineBreak >= 0 && lineBreak < end) {
                end = lineBreak;
            }
            String expression = clean(text.substring(valueStarts.get(index), end));
            if (!expression.isEmpty()) {
                assignments.add(new Assignment(names.get(index), expression));
            }
        }
        return assignments;
    }

    private static String clean(String expression) {
        return expression.replaceAll("[。．.，,；;、\\s]+$", "").trim();
    }

    private static boolean isNumber(String expression) {
        return NUMBER.matcher(expression).matches();
    }

    private record Assignment(String name, String expression) {
    }

    private static final class Parser {
        private final String input;
        private final List<Assignment> assignments;
        private final Map<String, BigDecimal> parameters;
        private int index;

        private Parser(String input, List<Assignment> assignments, Map<String, BigDecimal> parameters) {
            this.input = input;
            this.assignments = assignments;
            this.parameters = parameters;
        }

        private BigDecimal parse() {
            BigDecimal value = parseExpression();
            skip();
            if (index != input.length()) {
                throw new IllegalArgumentException("trailing input");
            }
            return value;
        }

        private BigDecimal parseExpression() {
            BigDecimal value = parseTerm();
            while (true) {
                skip();
                if (match('+')) {
                    value = value.add(parseTerm());
                } else if (match('-')) {
                    value = value.subtract(parseTerm());
                } else {
                    return value;
                }
            }
        }

        private BigDecimal parseTerm() {
            BigDecimal value = parseFactor();
            while (true) {
                skip();
                if (match('*')) {
                    value = value.multiply(parseFactor());
                } else if (match('/')) {
                    BigDecimal divisor = parseFactor();
                    if (divisor.compareTo(BigDecimal.ZERO) == 0) {
                        throw new IllegalArgumentException("division by zero");
                    }
                    value = value.divide(divisor, 8, RoundingMode.HALF_UP);
                } else {
                    return value;
                }
            }
        }

        private BigDecimal parseFactor() {
            skip();
            if (match('(')) {
                BigDecimal value = parseExpression();
                skip();
                if (!match(')')) {
                    throw new IllegalArgumentException("missing parenthesis");
                }
                return value;
            }
            if (match('-')) {
                return parseFactor().negate();
            }
            if (index < input.length() && Character.isDigit(input.charAt(index))) {
                int start = index;
                while (index < input.length() && (Character.isDigit(input.charAt(index)) || input.charAt(index) == '.')) {
                    index++;
                }
                return new BigDecimal(input.substring(start, index));
            }
            String name = readName();
            if (name.isEmpty()) {
                throw new IllegalArgumentException("expected value");
            }
            for (Assignment assignment : assignments) {
                if (assignment.name().equals(name) && isNumber(assignment.expression())) {
                    BigDecimal value = new BigDecimal(assignment.expression());
                    parameters.putIfAbsent(name, value);
                    return value;
                }
            }
            throw new IllegalArgumentException("unknown name");
        }

        private String readName() {
            int start = index;
            if (index < input.length() && isNameStart(input.charAt(index))) {
                index++;
                while (index < input.length() && isNamePart(input.charAt(index))) {
                    index++;
                }
            }
            return input.substring(start, index);
        }

        private boolean isNameStart(char character) {
            return Character.isLetter(character) || character == '_' || Character.isIdeographic(character);
        }

        private boolean isNamePart(char character) {
            return isNameStart(character) || Character.isDigit(character);
        }

        private void skip() {
            while (index < input.length() && Character.isWhitespace(input.charAt(index))) {
                index++;
            }
        }

        private boolean match(char expected) {
            skip();
            if (index < input.length() && input.charAt(index) == expected) {
                index++;
                return true;
            }
            return false;
        }
    }
}

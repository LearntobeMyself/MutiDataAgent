package com.mutidataagent.ask;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 用户指出上一轮回答混入了没问过的实体时（「我没说 AC/DC 啊」），
 * 不要把它当成一个新问题：回到上一轮真正的问题重新回答，并且不再提那个实体。
 */
final class AnswerChallenge {

    static final String REASON = "按上一轮原问题重新回答";

    /** 第一人称 + 没说/没问/没提 + 具体实体。没有「我」的「文档没有说明…」不算纠正。 */
    private static final Pattern CHALLENGED_ENTITY = Pattern.compile(
            "(?:我|本人)[^。！？]{0,10}?(?:并没有|没有|没)(?:说|问|提)(?:过|到)?\\s*[「\"'‘“]?"
                    + "([A-Za-z][A-Za-z0-9 .&/'’_-]{1,40}|[\\p{IsHan}]{2,10})"
                    + "[」\"'’”]?");

    private static final Pattern CORRECTION_CUE = Pattern.compile(
            "你(?:搞错|弄错|说错|答错|瞎说|胡说|记错)"
                    + "|不是我问的|我问的不是|我问的是"
                    + "|重新回答|请重答|答非所问"
                    + "|别把[^。！？]{0,16}(?:带|混|加)(?:进来|进去|进回答)");

    private static final String TRAILING_PARTICLES = "啊呀吧呢的了嘛哦，,。！？!? ";

    record Challenge(String excluded, String cause) {
    }

    private AnswerChallenge() {
    }

    static Challenge parse(String question) {
        if (question == null || question.isBlank()) {
            return null;
        }
        // 「我什么时候说 Miles Davis 了？」和「我没说 Miles Davis」是同一个意思。
        String text = question.trim()
                .replaceAll("(?:我|本人)(?:什么时候|啥时候|何时|哪里|哪儿|哪句)(说|问|提)", "我没$1");
        Matcher matcher = CHALLENGED_ENTITY.matcher(text);
        if (matcher.find()) {
            String excluded = cleanEntity(matcher.group(1));
            if (excluded != null) {
                return new Challenge(excluded, "用户指出上一轮回答混入了没有问到的「" + excluded + "」");
            }
        }
        if (CORRECTION_CUE.matcher(text).find()) {
            return new Challenge(null, "用户指出上一轮回答有误");
        }
        return null;
    }

    /** 上一轮真正的问题（跳过更早的纠正句）。 */
    static String previousQuestion(List<ConversationTurn> history) {
        if (history == null || history.isEmpty()) {
            return null;
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            ConversationTurn turn = history.get(i);
            if (turn == null) {
                continue;
            }
            String question = turn.question();
            if (question == null || question.isBlank()) {
                question = turn.resolvedQuestion();
            }
            if (question == null || question.isBlank()) {
                continue;
            }
            if (parse(question) != null) {
                continue;
            }
            return question.trim();
        }
        return null;
    }

    static String steering(String previousQuestion, String excluded) {
        StringBuilder note = new StringBuilder("用户在纠正上一轮回答。");
        if (excluded != null && !excluded.isBlank()) {
            note.append("上一轮回答混入了用户没有问过的「").append(excluded).append("」，那不是用户的问题。");
        } else {
            note.append("上一轮回答不是用户问的内容。");
        }
        note.append("本轮只回答上一轮的原问题：「").append(previousQuestion).append("」。");
        if (excluded != null && !excluded.isBlank()) {
            note.append("回答里不要再出现「").append(excluded).append("」，也不要复述上一轮的错误前提。");
        }
        note.append("如果工具结果不足以回答原问题，就直接说明检索到的内容不足，不要换一个实体来回答。");
        return note.toString();
    }

    /** Safety net: drop sentences that only repeat the unasked entity. */
    static String dropMentions(String answer, String excluded) {
        if (answer == null || answer.isBlank() || excluded == null || excluded.isBlank()) {
            return answer;
        }
        String needle = excluded.toLowerCase(Locale.ROOT);
        StringBuilder kept = new StringBuilder();
        for (String sentence : answer.split("(?<=[。！？!?])|\\n")) {
            if (sentence.toLowerCase(Locale.ROOT).contains(needle)) {
                continue;
            }
            if (sentence.isBlank()) {
                continue;
            }
            kept.append(sentence);
        }
        String cleaned = kept.toString().trim();
        if (cleaned.isEmpty()) {
            return "上一轮回答混入了你没有问到的「" + excluded + "」，那不是你的问题。"
                    + "这一轮只按你的原问题重新检索，工具结果里没有能回答它的内容。";
        }
        return cleaned;
    }

    private static String cleanEntity(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.replaceAll("[「」\"'‘’“”]", "").trim();
        int end = text.length();
        while (end > 0 && TRAILING_PARTICLES.indexOf(text.charAt(end - 1)) >= 0) {
            end--;
        }
        text = text.substring(0, end).trim();
        return text.isEmpty() ? null : text;
    }
}

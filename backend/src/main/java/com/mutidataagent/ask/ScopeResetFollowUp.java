package com.mutidataagent.ask;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 「我说的是…」这类自然修正的解析：用户不是在补充槽位，而是在**改口径**。
 *
 * 典型两例（实测会掉进澄清，体验很差）：
 *   上一问：姓氏是 Duffy 的员工有多少位？  答 1
 *   本问  ：我说的是所有的员工里          → 应理解为「所有的员工有多少位？」
 *   本问  ：我说的是全部                  → 同上，实体沿用上一问
 *
 * 只做一件事：识别"改口径"信号（全部 / 所有 / 我说的是…），把上一问的过滤条件去掉，
 * 保留它的实体与指标，拼成一句独立问句交给下游。识别不确定时返回 null，
 * 保持原有澄清行为——宁可多问一句，也不要猜错口径。
 */
final class ScopeResetFollowUp {

    /** 改口径信号：我说的是 / 我是说 / 不是…而是 / 全部 / 所有。 */
    private static final Pattern CORRECTION_PREFIX = Pattern.compile(
            "^(?:我(?:说|讲|指)的是|我(?:说|讲|指)的|我是说|我的意思是|不是这个|不，?是)");

    private static final Pattern SCOPE_ALL = Pattern.compile("^(?:所有的|全部|所有|全都|全体)");

    /** 指标词：出现任意一个就在其后截断，作为指标尾部。 */
    private static final Pattern METRIC = Pattern.compile(
            "有多少[位个张首条件次]?|多少[位个张首条件次]?|总[额数]|数量|条数|平均值|是多少|是几");

    private static final Pattern HAN = Pattern.compile("[\\p{IsHan}]{2,8}");

    /** 指向「上一轮那批结果」的说法由 PRIOR_RESULT_SET 处理，这里不抢。 */
    private static final Pattern PRIOR_RESULT = Pattern.compile("刚刚|刚才|上面|前面|上次|那\\d*个|这\\d*个");

    private ScopeResetFollowUp() {
    }

    /**
     * @return 重写后的独立问句；无法确定口径时返回 null
     */
    static String rewrite(String followUp, List<ConversationTurn> history) {
        if (followUp == null || history == null || history.isEmpty()) {
            return null;
        }
        String text = followUp.trim();
        if (text.isEmpty()) {
            return null;
        }
        if (text.contains("说错了") || PRIOR_RESULT.matcher(text).find() || METRIC.matcher(text).find()) {
            return null;
        }
        String stripped = CORRECTION_PREFIX.matcher(text).replaceFirst("").trim();
        boolean correction = stripped.length() != text.length();
        Matcher all = SCOPE_ALL.matcher(stripped);
        boolean scopeAll = all.find();
        if (!correction && !scopeAll) {
            return null;
        }
        String previous = lastAnsweredQuestion(history);
        if (previous == null) {
            return null;
        }
        Matcher metric = METRIC.matcher(previous);
        if (!metric.find()) {
            return null;
        }
        String metricTail = previous.substring(metric.start());
        String entity = entityFromScope(stripped, scopeAll ? all.end() : 0);
        if (entity == null) {
            entity = entityFromQuestion(previous, metric.start());
        }
        if (entity == null) {
            return null;
        }
        String rewritten = "所有的" + entity + metricTail;
        return rewritten.endsWith("？") || rewritten.endsWith("?") ? rewritten : rewritten + "？";
    }

    /** 从「所有的员工里」里取「员工」；取不到返回 null。 */
    private static String entityFromScope(String text, int from) {
        String rest = from > 0 && from <= text.length() ? text.substring(from) : text;
        rest = rest.replaceAll("[里中呢啊呀的？?，,。]+$", "").trim();
        rest = rest.replaceAll("^(?:是|指|说)+", "").trim();
        Matcher han = HAN.matcher(rest);
        if (!han.matches()) {
            return null;
        }
        if (METRIC.matcher(rest).find()) {
            return null;
        }
        return rest;
    }

    /** 上一问里指标之前的名词部分，取最后一个「的」之后的内容。 */
    private static String entityFromQuestion(String previous, int metricStart) {
        String head = previous.substring(0, metricStart).trim();
        if (head.isEmpty()) {
            return null;
        }
        int cut = head.lastIndexOf('的');
        String entity = cut >= 0 && cut + 1 < head.length() ? head.substring(cut + 1) : head;
        entity = entity.replaceAll("^[，,。\\s]+", "").trim();
        return HAN.matcher(entity).matches() ? entity : null;
    }

    private static String lastAnsweredQuestion(List<ConversationTurn> history) {
        for (int i = history.size() - 1; i >= 0; i--) {
            ConversationTurn turn = history.get(i);
            String resolved = turn.resolvedQuestion();
            if (resolved != null && !resolved.isBlank()) {
                return resolved;
            }
        }
        return null;
    }
}

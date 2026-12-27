package com.mutidataagent.ask;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * 工具调用参数的忠实度护栏。
 *
 * <p>多轮里模型会顺手把用户的新问题改写成上一问：实测输入「哪张专辑包含的曲目最多」，
 * 模型给 sql 工具的参数却是「客户 Astrid Gruber 的发票总额最多是多少？」，于是答成发票。
 * 改写本身是指代消解要用的手段（「他们」→「AC/DC」），但不能把用户问的对象换掉。
 *
 * <p>规则只拦一种情况：原句出现过业务对象词，改写后一个都不剩（对象被整体替换）。
 * 补实体、补时间、把代词换成人名都不触发，所以不会误伤合法改写。
 */
public final class FaithfulQuestionGuard {

    /** 对象词按类别归并，同义写法算同一个对象。 */
    private static final List<Set<String>> OBJECT_GROUPS = List.of(
            Set.of("专辑", "唱片", "album"),
            Set.of("曲目", "歌曲", "单曲", "track", "song"),
            Set.of("艺术家", "音乐家", "歌手", "乐队", "artist"),
            Set.of("播放列表", "歌单", "playlist"),
            Set.of("客户", "顾客", "customer"),
            Set.of("员工", "雇员", "employee"),
            Set.of("发票", "invoice"),
            Set.of("销售额", "销售", "sale"),
            Set.of("增长率", "增长", "growth"),
            Set.of("介质", "媒体类型", "mediatype"),
            Set.of("音乐类型", "流派", "genre"),
            Set.of("订单", "order"));

    private FaithfulQuestionGuard() {
    }

    /**
     * @return 应当交给下游工具的问题；模型没跑偏时原样返回 {@code rewritten}。
     */
    public static String restore(String original, String rewritten) {
        if (original == null || original.isBlank() || rewritten == null || rewritten.isBlank()) {
            return rewritten;
        }
        if (original.equals(rewritten)) {
            return rewritten;
        }
        Set<Integer> asked = objects(original);
        if (asked.isEmpty()) {
            return rewritten;
        }
        Set<Integer> kept = objects(rewritten);
        for (Integer group : asked) {
            if (kept.contains(group)) {
                return rewritten;
            }
        }
        return original;
    }

    /** 模型是否把用户问的对象整体换掉了。 */
    public static boolean drifted(String original, String rewritten) {
        return !Objects.equals(restore(original, rewritten), rewritten);
    }

    private static Set<Integer> objects(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        Set<Integer> hit = new LinkedHashSet<>();
        for (int group = 0; group < OBJECT_GROUPS.size(); group++) {
            for (String word : OBJECT_GROUPS.get(group)) {
                if (lower.contains(word)) {
                    hit.add(group);
                    break;
                }
            }
        }
        return hit;
    }
}

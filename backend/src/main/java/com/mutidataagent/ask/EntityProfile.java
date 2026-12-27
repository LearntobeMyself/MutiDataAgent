package com.mutidataagent.ask;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 「Aisha Duo 这个人是谁」这类身份问题的统一说法。
 *
 * <p>要修的错误说法：「文档中没有关于 Aisha Duo 的介绍，因此无法确认这个人是谁」。
 * 文档没有介绍，只能说明文档里没有对它的文字说明；这个名称明明在 Artist 表里，
 * 所以不能顺着「没法确认」滑到「没有这个人」。库里查得到，就必须先说库里有。
 */
public final class EntityProfile {

    /** 回答来自库内实体核对，不是文档检索；控制器据此不把这一轮判成失败。 */
    public static final String REASON = "库内有该实体，但文档没有介绍";

    private static final Pattern IDENTITY_TAIL = Pattern.compile(
            "^(?:这(?:个|位|支|名)?(?:人|艺术家|歌手|乐队|组合|客户|员工|艺人)?"
                    + "|那(?:个|位|支|名)?(?:人|艺术家|歌手|乐队|组合|客户|员工|艺人)?"
                    + "|他|她|它)?\\s*"
                    + "(?:是谁|是什么人|是什么样的|是干什么的|是做什么的|是干嘛的|是哪位"
                    + "|是谁啊|是什么|干什么的|做什么的)");

    /** 回答里的「文档里没有」这类措辞：只说文档没写，不等于库里没有。 */
    private static final String[] DOCUMENT_ABSENT = {
            "文档中没有", "文档里没有", "文档没有", "文档中找不到", "文档里找不到",
            "检索到的文档中", "没有直接回答", "证据不足", "资料不足", "现有资料"
    };

    private EntityProfile() {
    }

    /**
     * @return 身份问题里点名的实体名；不是身份问题、或没写名字时返回 null
     */
    public static String identitySubject(String question) {
        if (question == null || question.isBlank()) {
            return null;
        }
        String name = FollowUpResolver.namedSubjectOf(question);
        if (name == null) {
            return null;
        }
        String rest = question.trim().substring(name.length());
        String tail = rest.replaceAll("^[\\s，,、:：]+", "");
        return IDENTITY_TAIL.matcher(tail).find() ? name : null;
    }

    /** 这句话是不是只在说「文档里没写」。 */
    public static boolean saysOnlyDocumentMissing(String answer) {
        if (answer == null || answer.isBlank()) {
            return false;
        }
        for (String phrase : DOCUMENT_ABSENT) {
            if (answer.contains(phrase)) {
                return true;
            }
        }
        return false;
    }

    /** 库内已核实的实体。 */
    public record Hit(String name, String label, String table, List<Fact> facts) {
        public Hit {
            facts = facts == null ? List.of() : List.copyOf(facts);
        }
    }

    public record Fact(String label, int value) {
    }

    public static String compose(Hit hit) {
        StringBuilder text = new StringBuilder();
        text.append("数据库里确实有这位").append(hit.label())
                .append("「").append(hit.name()).append("」（").append(hit.table()).append(" 表）");
        if (hit.facts().isEmpty()) {
            text.append("。\n");
        } else {
            text.append("：");
            List<String> parts = new ArrayList<>();
            for (Fact fact : hit.facts()) {
                parts.add(fact.label() + " " + fact.value() + measureOf(fact.label()));
            }
            text.append(String.join("，", parts)).append("。\n");
        }
        text.append("已入库的文档中没有关于这位").append(hit.label())
                .append("的介绍，所以查不到风格、来历这类文字说明。");
        return text.toString();
    }

    private static String measureOf(String label) {
        return switch (label) {
            case "专辑" -> " 张";
            case "曲目" -> " 首";
            case "发票" -> " 张";
            default -> "";
        };
    }

    /** 回答里是否已经写明了库内事实（避免重复替换）。 */
    public static boolean alreadyStatesLibraryHit(String answer, Hit hit) {
        if (answer == null || hit == null) {
            return false;
        }
        Matcher matcher = Pattern.compile(Pattern.quote(hit.name())).matcher(answer);
        return matcher.find() && (answer.contains("数据库") || answer.contains("库里"));
    }
}

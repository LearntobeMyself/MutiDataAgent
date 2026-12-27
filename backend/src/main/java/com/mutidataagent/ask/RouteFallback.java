package com.mutidataagent.ask;

import java.util.List;

/**
 * 兜底工具的失败不该盖掉已经给出的回答。
 *
 * <p>典型场景：用户问「Aisha Duo 这个人是谁」。文档里没有这个人的介绍，RAG 如实说没查到；
 * 工具链随后兜底去查库，问句里没有业务字段，SQL 被 UnknownField 拒掉。这条「没法把问题对应到
 * 库里的表或字段」对用户毫无意义 —— 它会把前面那句诚实的回答顶掉，前端还会渲染成红色失败。
 *
 * <p>所以：另一个来源已经答出来、且回答非空时，这一路的兜底拒绝只记录在 trace 里，不当整体失败。
 */
public final class RouteFallback {

    private RouteFallback() {
    }

    /** 失败的那一步，是不是「另一个来源已经给出回答」之后的多余兜底。 */
    public static boolean isRedundant(AskResponse response, RouteStep failed) {
        if (response == null || failed == null) {
            return false;
        }
        String name = failed.name();
        if (!"SQL".equals(name) && !"RAG".equals(name)) {
            return false;
        }
        if (response.answer() == null || response.answer().isBlank()) {
            return false;
        }
        String other = "SQL".equals(name) ? "RAG" : "SQL";
        List<RouteStep> route = response.route();
        if (route == null) {
            return false;
        }
        for (RouteStep step : route) {
            if (step != null && other.equals(step.name()) && "SUCCESS".equals(step.status())) {
                return true;
            }
        }
        return false;
    }
}

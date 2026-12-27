package com.mutidataagent.ask;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 身份问题只在文档里查不到时，补一次库内核对，避免把「文档没介绍」说成「没有这个人」。
 */
@Component
public class EntityProfileAnswer {

    /** 替换后的一轮：命中实体用于会话记忆，未替换时 hit 为 null。 */
    public record Outcome(AskResponse response, EntityProfile.Hit hit) {
    }

    private final EntityProfileLookup lookup;

    public EntityProfileAnswer(EntityProfileLookup lookup) {
        this.lookup = lookup;
    }

    public Outcome applyIfNeeded(String question, String catalog, AskResponse executed) {
        if (executed == null) {
            return new Outcome(executed, null);
        }
        String name = EntityProfile.identitySubject(question);
        if (name == null || !EntityProfile.saysOnlyDocumentMissing(executed.answer())) {
            return new Outcome(executed, null);
        }
        EntityProfile.Hit hit;
        try {
            hit = lookup.find(catalog, name);
        } catch (RuntimeException ex) {
            return new Outcome(executed, null);
        }
        if (hit == null) {
            return new Outcome(executed, null);
        }
        String answer = EntityProfile.compose(hit);
        return new Outcome(executed.withAnswer(answer).withRoute(routeWith(executed.route(), hit)).withReason(EntityProfile.REASON), hit);
    }

    private static List<RouteStep> routeWith(List<RouteStep> route, EntityProfile.Hit hit) {
        List<RouteStep> steps = new ArrayList<>(route == null ? List.of() : route);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("name", hit.name());
        details.put("table", hit.table());
        details.put("exists", true);
        if (!hit.facts().isEmpty()) {
            Map<String, Integer> facts = new LinkedHashMap<>();
            for (EntityProfile.Fact fact : hit.facts()) {
                facts.put(fact.label(), fact.value());
            }
            details.put("facts", facts);
        }
        RouteStep step = new RouteStep("Entity Profile", "SUCCESS", Map.copyOf(details));
        // 放在形成答案之前，读起来才是「先核对库，再说文档没有介绍」。
        int at = steps.size();
        for (int i = 0; i < steps.size(); i++) {
            if ("Final Answer".equals(steps.get(i).name())) {
                at = i;
                break;
            }
        }
        steps.add(at, step);
        return List.copyOf(steps);
    }
}

package com.mutidataagent.clarify;

import java.util.List;
import java.util.Map;

public record SlotCheck(Map<String, String> slots, List<String> missing, String clarificationQuestion) {

    public boolean needsClarification() {
        return missing != null && !missing.isEmpty();
    }
}

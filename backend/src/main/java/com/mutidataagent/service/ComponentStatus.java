package com.mutidataagent.service;

import com.fasterxml.jackson.annotation.JsonIgnore;

public record ComponentStatus(String status, String detail) {

    public static ComponentStatus up(String detail) {
        return new ComponentStatus("UP", detail);
    }

    public static ComponentStatus down(String detail) {
        return new ComponentStatus("DOWN", detail);
    }

    @JsonIgnore
    public boolean isUp() {
        return "UP".equals(status);
    }
}

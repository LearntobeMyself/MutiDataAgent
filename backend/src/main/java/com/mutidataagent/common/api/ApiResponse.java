package com.mutidataagent.common.api;

import com.fasterxml.jackson.annotation.JsonInclude;

public class ApiResponse<T> {

    private boolean success;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String code;
    private String message;
    private T data;

    public static <T> ApiResponse<T> ok(T data) {
        ApiResponse<T> response = new ApiResponse<>();
        response.success = true;
        response.message = "ok";
        response.data = data;
        return response;
    }

    public static <T> ApiResponse<T> fail(String message, T data) {
        return fail(null, message, data);
    }

    public static <T> ApiResponse<T> fail(String code, String message) {
        return fail(code, message, null);
    }

    public static <T> ApiResponse<T> fail(String code, String message, T data) {
        ApiResponse<T> response = new ApiResponse<>();
        response.success = false;
        response.code = code;
        response.message = message;
        response.data = data;
        return response;
    }

    public boolean isSuccess() {
        return success;
    }

    public String getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }

    public T getData() {
        return data;
    }
}

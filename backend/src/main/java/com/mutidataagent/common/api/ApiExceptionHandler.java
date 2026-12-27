package com.mutidataagent.common.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> unreadable(HttpMessageNotReadableException ex) {
        log.warn("rejected unreadable request", ex);
        String raw = ex.getMessage() == null ? "" : ex.getMessage();
        if (raw.contains("Required request body is missing")) {
            return badRequest("MISSING_FIELD", "缺少请求体");
        }
        if (isTypeMismatch(ex)) {
            return badRequest("TYPE_ERROR", "字段类型不正确");
        }
        return badRequest("BAD_JSON", "请求体不是合法 JSON");
    }

    @ExceptionHandler({
            MissingServletRequestParameterException.class,
            MissingServletRequestPartException.class
    })
    public ResponseEntity<ApiResponse<Void>> missing(Exception ex) {
        log.warn("rejected incomplete request", ex);
        return badRequest("MISSING_FIELD", "缺少必填字段");
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> typeMismatch(MethodArgumentTypeMismatchException ex) {
        log.warn("rejected mistyped argument", ex);
        return badRequest("TYPE_ERROR", "字段类型不正确");
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> mediaType(HttpMediaTypeNotSupportedException ex) {
        log.warn("rejected unsupported media type", ex);
        return badRequest("TYPE_ERROR", "请求类型不正确");
    }

    @ExceptionHandler({NoHandlerFoundException.class, NoResourceFoundException.class})
    public ResponseEntity<ApiResponse<Void>> notFound(Exception ex) {
        log.warn("rejected unknown route");
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiResponse.fail("NOT_FOUND", "接口不存在"));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> methodNotAllowed(HttpRequestMethodNotSupportedException ex) {
        log.warn("rejected unsupported method");
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .body(ApiResponse.fail("METHOD_NOT_ALLOWED", "请求方法不正确"));
    }

    @ExceptionHandler(QuestionTooLongException.class)
    public ResponseEntity<ApiResponse<Void>> questionTooLong(QuestionTooLongException ex) {
        log.warn("rejected oversized question");
        // Keep HTTP 200 so oversized questions match empty-question soft-fail style.
        return ResponseEntity.ok(ApiResponse.fail("QUESTION_TOO_LONG", ex.getMessage()));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Void>> tooLarge(MaxUploadSizeExceededException ex) {
        log.warn("rejected oversized upload", ex);
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(ApiResponse.fail("FILE_TOO_LARGE", "文件超过大小限制"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> unexpected(Exception ex) {
        log.error("unhandled api error", ex);
        PublicError error = PublicError.of(ex);
        HttpStatus status = "PYTHON_UNAVAILABLE".equals(error.code()) || error.code().startsWith("LLM_")
                ? HttpStatus.BAD_GATEWAY
                : HttpStatus.INTERNAL_SERVER_ERROR;
        return ResponseEntity.status(status).body(ApiResponse.fail(error.code(), error.message()));
    }

    private static ResponseEntity<ApiResponse<Void>> badRequest(String code, String message) {
        return ResponseEntity.badRequest().body(ApiResponse.fail(code, message));
    }

    private static boolean isTypeMismatch(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            String name = current.getClass().getName();
            if (name.contains("MismatchedInput") || name.contains("InvalidFormat")) {
                return true;
            }
            String message = current.getMessage();
            if (message != null && (message.contains("Cannot deserialize") || message.contains("MismatchedInput"))) {
                return true;
            }
        }
        return false;
    }
}

package com.mutidataagent.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mutidataagent.common.api.ApiResponse;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;

/**
 * 基于 Bucket4j 的按客户端 IP 限流：
 * <ul>
 *   <li>普通 Ask/RAG/NL2SQL —— 低成本桶。</li>
 *   <li>文档上传/OCR —— 高成本桶。</li>
 *   <li>模型设置 —— 管理员低频桶。</li>
 * </ul>
 * 超限时返回 429 并携带 Retry-After。
 */
public class RateLimitFilter extends OncePerRequestFilter {

    private enum Category {
        ASK, UPLOAD, SETTINGS
    }

    private final ObjectMapper objectMapper;
    private final int askCapacity;
    private final Duration askWindow;
    private final int uploadCapacity;
    private final Duration uploadWindow;
    private final int settingsCapacity;
    private final Duration settingsWindow;

    private final ConcurrentMap<String, Bucket> askBuckets = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Bucket> uploadBuckets = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Bucket> settingsBuckets = new ConcurrentHashMap<>();

    public RateLimitFilter(
            ObjectMapper objectMapper,
            int askCapacity, long askWindowSeconds,
            int uploadCapacity, long uploadWindowSeconds,
            int settingsCapacity, long settingsWindowSeconds) {
        this.objectMapper = objectMapper;
        this.askCapacity = askCapacity;
        this.askWindow = Duration.ofSeconds(askWindowSeconds);
        this.uploadCapacity = uploadCapacity;
        this.uploadWindow = Duration.ofSeconds(uploadWindowSeconds);
        this.settingsCapacity = settingsCapacity;
        this.settingsWindow = Duration.ofSeconds(settingsWindowSeconds);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Category category = categorize(request);
        if (category == null) {
            chain.doFilter(request, response);
            return;
        }
        Bucket bucket = bucketFor(category, clientKey(request));
        ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);
        if (probe.isConsumed()) {
            chain.doFilter(request, response);
            return;
        }
        long retryAfterSeconds = Math.max(1, TimeUnit.NANOSECONDS.toSeconds(probe.getNanosToWaitForRefill()));
        response.setStatus(429);
        response.setHeader("Retry-After", String.valueOf(retryAfterSeconds));
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(objectMapper.writeValueAsString(
                ApiResponse.fail("RATE_LIMITED", "请求过于频繁，请稍后重试")));
    }

    private Bucket bucketFor(Category category, String client) {
        ConcurrentMap<String, Bucket> map = switch (category) {
            case ASK -> askBuckets;
            case UPLOAD -> uploadBuckets;
            case SETTINGS -> settingsBuckets;
        };
        return map.computeIfAbsent(client, key -> Bucket.builder().addLimit(bandwidth(category)).build());
    }

    private Bandwidth bandwidth(Category category) {
        return switch (category) {
            case ASK -> Bandwidth.simple(askCapacity, askWindow);
            case UPLOAD -> Bandwidth.simple(uploadCapacity, uploadWindow);
            case SETTINGS -> Bandwidth.simple(settingsCapacity, settingsWindow);
        };
    }

    private static Category categorize(HttpServletRequest request) {
        String method = request.getMethod();
        String uri = request.getRequestURI();
        if ("POST".equals(method)) {
            switch (uri) {
                case "/api/ask":
                case "/api/ask/stream":
                case "/api/rag/ask":
                case "/api/nl2sql":
                    return Category.ASK;
                case "/api/documents":
                    return Category.UPLOAD;
                default:
                    return null;
            }
        }
        if (("/api/llm/settings".equals(uri)) && ("GET".equals(method) || "PUT".equals(method))) {
            return Category.SETTINGS;
        }
        return null;
    }

    private static String clientKey(HttpServletRequest request) {
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            int comma = xff.indexOf(',');
            return (comma >= 0 ? xff.substring(0, comma) : xff).trim();
        }
        String addr = request.getRemoteAddr();
        return (addr == null || addr.isBlank()) ? "unknown" : addr;
    }
}
package com.mutidataagent.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mutidataagent.common.api.ApiResponse;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;

/**
 * 把 Bearer 令牌翻译为 Spring Security 的 USER/ADMIN 角色。
 * <ul>
 *   <li>未配置任何令牌时保持匿名可用（本地脚本），并授予全部角色。</li>
 *   <li>配置令牌后，/api 路径（除 health 与 CORS 预检）必须携带 Bearer 令牌，否则 401。</li>
 *   <li>仍保留编码绕过防护：%61 等转义不得绕过 /api 鉴权。</li>
 * </ul>
 */
public class ApiTokenAuthenticationFilter extends OncePerRequestFilter {

    private final String userToken;
    private final String adminToken;
    private final ObjectMapper objectMapper;

    public ApiTokenAuthenticationFilter(String userToken, String adminToken, ObjectMapper objectMapper) {
        this.userToken = userToken == null ? "" : userToken.trim();
        this.adminToken = adminToken == null ? "" : adminToken.trim();
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (userToken.isEmpty() && adminToken.isEmpty()) {
            authenticateAs("local-dev", "ROLE_USER", "ROLE_ADMIN");
            chain.doFilter(request, response);
            return;
        }
        if (allowsAnonymous(request.getMethod(), request.getRequestURI())) {
            chain.doFilter(request, response);
            return;
        }
        String bearer = bearerOf(request.getHeader("Authorization"));
        if (!adminToken.isEmpty() && adminToken.equals(bearer)) {
            authenticateAs("admin", "ROLE_ADMIN", "ROLE_USER");
        } else if (!userToken.isEmpty() && userToken.equals(bearer)) {
            authenticateAs("user", "ROLE_USER");
        } else {
            SecurityContextHolder.clearContext();
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write(objectMapper.writeValueAsString(
                    ApiResponse.fail("UNAUTHORIZED", "需要访问令牌")));
            return;
        }
        chain.doFilter(request, response);
    }

    private static String bearerOf(String header) {
        if (header == null) {
            return null;
        }
        return header.startsWith("Bearer ") ? header.substring(7).trim() : header.trim();
    }

    private static void authenticateAs(String principal, String... roles) {
        List<GrantedAuthority> authorities = Arrays.stream(roles)
                .map(SimpleGrantedAuthority::new)
                .map(GrantedAuthority.class::cast)
                .toList();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, authorities));
    }

    /**
     * 与旧版 ApiTokenFilter 相同的解码/规范化逻辑，防止转义绕过。
     */
    static boolean allowsAnonymous(String method, String requestUri) {
        if ("OPTIONS".equalsIgnoreCase(method)) {
            return true;
        }
        String once = decodePath(requestUri);
        if (once == null) {
            return false;
        }
        String oncePath = normalizePath(once);
        if (oncePath == null) {
            return false;
        }
        if (isHealth(oncePath)) {
            return true;
        }
        if (isApi(oncePath)) {
            return false;
        }
        if (once.indexOf('%') >= 0) {
            String twice = decodePath(once);
            if (twice == null) {
                return false;
            }
            String twicePath = normalizePath(twice);
            if (twicePath == null || (isApi(twicePath) && !isHealth(twicePath))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isHealth(String path) {
        return "/api/health".equalsIgnoreCase(path);
    }

    private static boolean isApi(String path) {
        return "/api".equalsIgnoreCase(path) || path.regionMatches(true, 0, "/api/", 0, 5);
    }

    private static String decodePath(String raw) {
        if (raw == null || raw.isBlank()) {
            return "/";
        }
        String path = raw;
        int query = path.indexOf('?');
        if (query >= 0) {
            path = path.substring(0, query);
        }
        try {
            return URLDecoder.decode(path.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static String normalizePath(String decoded) {
        String path = decoded.replace('\\', '/');
        if (!path.startsWith("/")) {
            path = "/" + path;
        }
        ArrayDeque<String> segments = new ArrayDeque<>();
        for (String rawSegment : path.split("/", -1)) {
            int semicolon = rawSegment.indexOf(';');
            String segment = semicolon >= 0 ? rawSegment.substring(0, semicolon) : rawSegment;
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if ("..".equals(segment)) {
                if (segments.isEmpty()) {
                    return null;
                }
                segments.removeLast();
                continue;
            }
            if (segment.indexOf('\0') >= 0) {
                return null;
            }
            segments.addLast(segment);
        }
        if (segments.isEmpty()) {
            return "/";
        }
        StringBuilder normalized = new StringBuilder();
        for (String segment : segments) {
            normalized.append('/').append(segment);
        }
        return normalized.toString();
    }
}
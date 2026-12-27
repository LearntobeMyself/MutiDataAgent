package com.mutidataagent.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mutidataagent.common.api.ApiResponse;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Last-resort mapping: if the container still emits 400 for a path that
 * contained {@code ..}, rewrite the client-visible result to JSON 404.
 * Primary fix remains {@link TomcatPathCustomizer}.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SuspiciousUriErrorFilter extends OncePerRequestFilter {

    private final ObjectMapper objectMapper;

    public SuspiciousUriErrorFilter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        String uri = request.getRequestURI();
        if (uri != null && uri.contains("..")) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            objectMapper.writeValue(response.getOutputStream(), ApiResponse.fail("NOT_FOUND", "接口不存在"));
            return;
        }
        filterChain.doFilter(request, response);
    }
}

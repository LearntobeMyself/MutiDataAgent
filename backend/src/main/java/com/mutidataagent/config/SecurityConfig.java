package com.mutidataagent.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mutidataagent.common.api.ApiResponse;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.io.IOException;
import java.util.List;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            ApiTokenAuthenticationFilter authFilter,
            RateLimitFilter rateLimitFilter,
            ObjectMapper objectMapper) throws Exception {
        http
            .csrf(AbstractHttpConfigurer::disable)
            .cors(cors -> cors.configurationSource(corsConfigurationSource()))
            .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .formLogin(AbstractHttpConfigurer::disable)
            .httpBasic(AbstractHttpConfigurer::disable)
            .logout(AbstractHttpConfigurer::disable)
            .exceptionHandling(ex -> ex
                .authenticationEntryPoint((request, response, e) ->
                    writeBody(response, HttpServletResponse.SC_UNAUTHORIZED,
                            ApiResponse.fail("UNAUTHORIZED", "需要访问令牌"), objectMapper))
                .accessDeniedHandler((request, response, e) ->
                    writeBody(response, HttpServletResponse.SC_FORBIDDEN,
                            ApiResponse.fail("FORBIDDEN", "无权限执行该操作"), objectMapper)))
            .authorizeHttpRequests(auth -> auth
                // SSE 完成后的 ASYNC 再分发不再带上原请求的登录态。
                // 不放行的话，回答已经写出，连接却被 Access Denied 拖住不关。
                .dispatcherTypeMatchers(DispatcherType.ASYNC).permitAll()
                .requestMatchers(HttpMethod.OPTIONS).permitAll()
                .requestMatchers("/api/health").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/ask", "/api/ask/stream").hasAnyRole("USER", "ADMIN")
                .requestMatchers(HttpMethod.GET, "/api/ask/status/**").hasAnyRole("USER", "ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/rag/ask").hasAnyRole("USER", "ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/nl2sql").hasAnyRole("USER", "ADMIN")
                .requestMatchers(HttpMethod.GET, "/api/documents").hasAnyRole("USER", "ADMIN")
                .requestMatchers(HttpMethod.GET, "/api/llm/settings").hasRole("ADMIN")
                .requestMatchers(HttpMethod.PUT, "/api/llm/settings").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/documents").hasRole("ADMIN")
                .requestMatchers(HttpMethod.DELETE, "/api/documents/**").hasRole("ADMIN")
                .anyRequest().permitAll())
            .addFilterBefore(authFilter, UsernamePasswordAuthenticationFilter.class)
            .addFilterBefore(rateLimitFilter, ApiTokenAuthenticationFilter.class);
        return http.build();
    }

    @Bean
    public ApiTokenAuthenticationFilter apiTokenAuthenticationFilter(
            @Value("${app.auth.token:}") String userToken,
            @Value("${app.auth.admin-token:}") String adminToken,
            ObjectMapper objectMapper) {
        return new ApiTokenAuthenticationFilter(userToken, adminToken, objectMapper);
    }

    @Bean
    public RateLimitFilter rateLimitFilter(
            @Value("${app.rate-limit.ask-capacity:60}") int askCapacity,
            @Value("${app.rate-limit.ask-window-seconds:60}") long askWindowSeconds,
            @Value("${app.rate-limit.upload-capacity:10}") int uploadCapacity,
            @Value("${app.rate-limit.upload-window-seconds:60}") long uploadWindowSeconds,
            @Value("${app.rate-limit.settings-capacity:10}") int settingsCapacity,
            @Value("${app.rate-limit.settings-window-seconds:120}") long settingsWindowSeconds,
            ObjectMapper objectMapper) {
        return new RateLimitFilter(objectMapper,
                askCapacity, askWindowSeconds,
                uploadCapacity, uploadWindowSeconds,
                settingsCapacity, settingsWindowSeconds);
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(List.of("http://localhost:5173", "http://127.0.0.1:5173"));
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", config);
        return source;
    }

    private static void writeBody(HttpServletResponse response, int status, ApiResponse<?> body, ObjectMapper mapper)
            throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        mapper.writeValue(response.getWriter(), body);
    }
}
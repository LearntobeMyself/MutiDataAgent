package com.mutidataagent.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.assertj.core.api.Assertions.assertThat;

class ApiTokenAuthenticationFilterTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void noTokenConfiguredGrantsAllRoles() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter("", "").doFilter(new MockHttpServletRequest("POST", "/api/ask"), response, continueChain());
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(SecurityContextHolder.getContext().getAuthentication().getAuthorities())
                .extracting(GrantedAuthority::getAuthority)
                .containsExactlyInAnyOrder("ROLE_USER", "ROLE_ADMIN");
        SecurityContextHolder.clearContext();
    }

    @Test
    void missingTokenOnProtectedApiIsRejected() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter("user-tok", "admin-tok").doFilter(
                new MockHttpServletRequest("POST", "/api/ask"), response, continueChain());
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("UNAUTHORIZED");
    }

    @Test
    void encodedApiPrefixCannotSkipTheToken() throws Exception {
        assertRejected("/%61pi/nl2sql");
        assertRejected("/ap%69/documents");
        assertRejected("/docs/../api/nl2sql");
        assertRejected("/%2561pi/nl2sql");
        assertRejected("/api/nl2sql%00");
    }

    @Test
    void validUserTokenGetsUserRole() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/ask");
        request.addHeader("Authorization", "Bearer user-tok");
        filter("user-tok", "admin-tok").doFilter(request, response, continueChain());
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(SecurityContextHolder.getContext().getAuthentication().getAuthorities())
                .extracting(GrantedAuthority::getAuthority)
                .containsExactly("ROLE_USER");
        SecurityContextHolder.clearContext();
    }

    @Test
    void validAdminTokenGetsAdminRole() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/ask");
        request.addHeader("Authorization", "Bearer admin-tok");
        filter("user-tok", "admin-tok").doFilter(request, response, continueChain());
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(SecurityContextHolder.getContext().getAuthentication().getAuthorities())
                .extracting(GrantedAuthority::getAuthority)
                .containsExactlyInAnyOrder("ROLE_ADMIN", "ROLE_USER");
        SecurityContextHolder.clearContext();
    }

    @Test
    void healthAndOptionsStayOpen() throws Exception {
        MockHttpServletResponse health = new MockHttpServletResponse();
        filter("user-tok", "admin-tok").doFilter(
                new MockHttpServletRequest("GET", "/api/health"), health, continueChain());
        assertThat(health.getStatus()).isEqualTo(200);

        MockHttpServletResponse options = new MockHttpServletResponse();
        filter("user-tok", "admin-tok").doFilter(
                new MockHttpServletRequest("OPTIONS", "/api/ask"), options, continueChain());
        assertThat(options.getStatus()).isEqualTo(200);
    }

    private void assertRejected(String path) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter("user-tok", "admin-tok").doFilter(
                new MockHttpServletRequest("POST", path), response, continueChain());
        assertThat(response.getStatus()).as(path).isEqualTo(401);
    }

    private ApiTokenAuthenticationFilter filter(String user, String admin) {
        return new ApiTokenAuthenticationFilter(user, admin, objectMapper);
    }

    private static FilterChain continueChain() {
        return (request, response) -> {};
    }
}
package com.mutidataagent.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimitFilterTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private RateLimitFilter filter(int askCapacity, int uploadCapacity, int settingsCapacity) {
        return new RateLimitFilter(objectMapper, askCapacity, 60, uploadCapacity, 60, settingsCapacity, 120);
    }

    @Test
    void askIsRateLimitedAfterCapacity() throws Exception {
        RateLimitFilter f = filter(2, 10, 10);
        MockHttpServletRequest ask = new MockHttpServletRequest("POST", "/api/ask");
        assertThat(run(f, ask).getStatus()).isEqualTo(200);
        assertThat(run(f, ask).getStatus()).isEqualTo(200);

        MockHttpServletResponse third = run(f, ask);
        assertThat(third.getStatus()).isEqualTo(429);
        assertThat(third.getHeader("Retry-After")).isNotNull();
        assertThat(third.getContentAsString()).contains("RATE_LIMITED");
    }

    @Test
    void uploadBucketIsIndependentFromAsk() throws Exception {
        RateLimitFilter f = filter(1, 1, 10);
        MockHttpServletRequest ask = new MockHttpServletRequest("POST", "/api/ask");
        assertThat(run(f, ask).getStatus()).isEqualTo(200);

        MockHttpServletResponse firstUpload = run(f, new MockHttpServletRequest("POST", "/api/documents"));
        assertThat(firstUpload.getStatus()).isEqualTo(200);
        assertThat(run(f, new MockHttpServletRequest("POST", "/api/documents")).getStatus()).isEqualTo(429);
    }

    @Test
    void settingsBucketIsSeparateAndLowFrequency() throws Exception {
        RateLimitFilter f = filter(10, 10, 1);
        MockHttpServletRequest getSettings = new MockHttpServletRequest("GET", "/api/llm/settings");
        assertThat(run(f, getSettings).getStatus()).isEqualTo(200);
        assertThat(run(f, getSettings).getStatus()).isEqualTo(429);

        // 设置桶单独耗尽不影响 ask 桶。
        assertThat(run(f, new MockHttpServletRequest("POST", "/api/ask")).getStatus()).isEqualTo(200);
    }

    @Test
    void healthAndOptionsAreNotRateLimited() throws Exception {
        RateLimitFilter f = filter(1, 1, 1);
        MockHttpServletResponse health = run(f, new MockHttpServletRequest("GET", "/api/health"));
        assertThat(health.getStatus()).isEqualTo(200);
        MockHttpServletResponse options = run(f, new MockHttpServletRequest("OPTIONS", "/api/ask"));
        assertThat(options.getStatus()).isEqualTo(200);
    }

    private MockHttpServletResponse run(RateLimitFilter f, MockHttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        f.doFilter(request, response, (FilterChain) (req, res) -> {});
        return response;
    }
}
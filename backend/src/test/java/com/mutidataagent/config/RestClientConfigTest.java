package com.mutidataagent.config;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class RestClientConfigTest {

    @Test
    void configuredTokenIsSentToThePythonService() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://python");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClient client = RestClientConfig.withToken(builder, " demo-token ").build();
        server.expect(requestTo("http://python/documents/parse"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer demo-token"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        client.post().uri("/documents/parse").retrieve().toBodilessEntity();
        server.verify();
    }

    @Test
    void emptyTokenAddsNoAuthorizationHeader() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://python");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClient client = RestClientConfig.withToken(builder, " ").build();
        server.expect(requestTo("http://python/health"))
                .andExpect(headerDoesNotExist())
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        client.get().uri("/health").retrieve().toBodilessEntity();
        server.verify();
    }

    private static org.springframework.test.web.client.RequestMatcher headerDoesNotExist() {
        return request -> org.assertj.core.api.Assertions.assertThat(request.getHeaders().get(HttpHeaders.AUTHORIZATION)).isNull();
    }
}

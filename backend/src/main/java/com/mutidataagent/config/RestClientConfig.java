package com.mutidataagent.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

@Configuration
public class RestClientConfig {

    @Bean
    public RestClient pythonRestClient(
            @Value("${app.python.base-url}") String baseUrl,
            @Value("${app.auth.token:}") String token) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(2));
        return withToken(RestClient.builder().baseUrl(baseUrl).requestFactory(factory), token).build();
    }

    @Bean(name = "documentPythonRestClient")
    public RestClient documentPythonRestClient(
            @Value("${app.python.base-url}") String baseUrl,
            @Value("${app.auth.token:}") String token) {
        // JDK HttpClient reuses connections under concurrent cold embeds; the previous
        // SimpleClientHttpRequestFactory opened a fresh TCP socket per call.
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofMinutes(10));
        return withToken(RestClient.builder().baseUrl(baseUrl).requestFactory(factory), token).build();
    }

    static RestClient.Builder withToken(RestClient.Builder builder, String token) {
        if (token != null && !token.isBlank()) {
            builder.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token.trim());
        }
        return builder;
    }
}

package com.mutidataagent.config;

import org.apache.catalina.connector.Connector;
import org.springframework.boot.web.embedded.tomcat.TomcatConnectorCustomizer;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * Allow URI normalization for paths like {@code /api/x/../../etc/passwd}
 * so Spring can return JSON 404 instead of rejecting before the dispatcher.
 * Paths that escape the URL root still get Tomcat 400 (unparseable).
 */
@Configuration
public class TomcatPathCustomizer implements WebServerFactoryCustomizer<TomcatServletWebServerFactory>, Ordered {

    @Bean
    TomcatConnectorCustomizer allowNormalizedParentPaths() {
        return (Connector connector) -> connector.setRejectSuspiciousURIs(false);
    }

    @Override
    public void customize(TomcatServletWebServerFactory factory) {
        factory.addConnectorCustomizers(allowNormalizedParentPaths());
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}

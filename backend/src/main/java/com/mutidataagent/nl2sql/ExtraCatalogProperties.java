package com.mutidataagent.nl2sql;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Extra domains are declared in configuration. The HTTP request may only name one.
 */
@ConfigurationProperties(prefix = "app.nl2sql.extra")
public class ExtraCatalogProperties {

    private Map<String, Source> catalogs = new LinkedHashMap<>();

    public Map<String, Source> getCatalogs() {
        return catalogs;
    }

    public void setCatalogs(Map<String, Source> catalogs) {
        this.catalogs = catalogs == null ? new LinkedHashMap<>() : catalogs;
    }

    public static class Source {

        private String schema;
        private String jdbcUrl;
        private String username = "sa";
        private String password = "";

        public String getSchema() {
            return schema;
        }

        public void setSchema(String schema) {
            this.schema = schema;
        }

        public String getJdbcUrl() {
            return jdbcUrl;
        }

        public void setJdbcUrl(String jdbcUrl) {
            this.jdbcUrl = jdbcUrl;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }
    }
}

package com.mutidataagent.nl2sql;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mutidataagent.nl2sql.schema.SchemaCatalog;
import com.mutidataagent.nl2sql.schema.SchemaDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Loads domains that are not Chinook or AdventureWorks from configured schema files.
 */
@Component
@EnableConfigurationProperties(ExtraCatalogProperties.class)
public class ExtraCatalogRegistrar implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ExtraCatalogRegistrar.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final ExtraCatalogProperties properties;
    private final Nl2SqlService nl2SqlService;

    public ExtraCatalogRegistrar(ExtraCatalogProperties properties, Nl2SqlService nl2SqlService) {
        this.properties = properties;
        this.nl2SqlService = nl2SqlService;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        for (var entry : properties.getCatalogs().entrySet()) {
            ExtraCatalogProperties.Source source = entry.getValue();
            if (source == null || blank(source.getSchema()) || blank(source.getJdbcUrl())) {
                throw new IllegalStateException("extra catalog " + entry.getKey() + " needs a schema file and a jdbc url");
            }
            SchemaCatalog catalog = readCatalog(source.getSchema());
            nl2SqlService.registerCatalog(entry.getKey(), catalog, dataSource(source));
            log.info("registered extra nl2sql catalog {}", entry.getKey());
        }
    }

    static SchemaCatalog readCatalog(String location) throws IOException {
        if (location == null || location.isBlank() || location.contains("..")) {
            throw new IllegalArgumentException("schema path is invalid");
        }
        if (location.startsWith("classpath:")) {
            String path = location.substring("classpath:".length());
            if (!path.startsWith("/")) {
                path = "/" + path;
            }
            try (InputStream input = ExtraCatalogRegistrar.class.getResourceAsStream(path)) {
                if (input == null) {
                    throw new IllegalArgumentException("schema resource is missing");
                }
                return new SchemaCatalog(MAPPER.readValue(input, SchemaDocument.class));
            }
        }
        Path file = Path.of(location).normalize();
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("schema file is missing");
        }
        return new SchemaCatalog(MAPPER.readValue(file.toFile(), SchemaDocument.class));
    }

    private static DataSource dataSource(ExtraCatalogProperties.Source source) {
        DriverManagerDataSource dataSource = new DriverManagerDataSource();
        dataSource.setUrl(source.getJdbcUrl());
        dataSource.setUsername(source.getUsername() == null ? "" : source.getUsername());
        dataSource.setPassword(source.getPassword() == null ? "" : source.getPassword());
        return dataSource;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}

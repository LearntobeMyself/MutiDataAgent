package com.mutidataagent.nl2sql.schema;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Component
public class SchemaCatalog {

    private final SchemaDocument document;

    @Autowired
    public SchemaCatalog() {
        this(loadResource("/schema/chinook-schema.json"));
    }

    public SchemaCatalog(SchemaDocument document) {
        this.document = document;
    }

    public static SchemaCatalog fromClasspath(String resourcePath) {
        return new SchemaCatalog(loadResource(resourcePath));
    }

    public List<TableDef> tables() {
        return document.tables();
    }

    public List<RelationDef> relations() {
        return document.relations();
    }

    public Set<String> tableNames() {
        return document.tables().stream().map(TableDef::name).collect(Collectors.toSet());
    }

    private static SchemaDocument loadResource(String resourcePath) {
        try (InputStream input = SchemaCatalog.class.getResourceAsStream(resourcePath)) {
            if (input == null) {
                throw new IllegalStateException("Missing classpath resource " + resourcePath);
            }
            return new ObjectMapper().readValue(input, SchemaDocument.class);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load schema catalog " + resourcePath, ex);
        }
    }
}

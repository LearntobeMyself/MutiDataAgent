package com.mutidataagent.nl2sql.schema;

import java.util.List;

public record SchemaLink(
        List<String> tables,
        List<String> columns,
        List<String> reasons,
        String schemaText
) {
    public static SchemaLink none() {
        return new SchemaLink(List.of(), List.of(), List.of(), "");
    }
}

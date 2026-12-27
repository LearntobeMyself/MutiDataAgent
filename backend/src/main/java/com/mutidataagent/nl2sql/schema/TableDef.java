package com.mutidataagent.nl2sql.schema;

import java.util.List;

public record TableDef(String name, String description, List<String> aliases, List<ColumnDef> columns) {
}

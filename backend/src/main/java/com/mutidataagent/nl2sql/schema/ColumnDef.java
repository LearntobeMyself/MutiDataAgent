package com.mutidataagent.nl2sql.schema;

import java.util.List;

public record ColumnDef(String name, String dataType, String description, List<String> aliases) {
}

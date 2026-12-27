package com.mutidataagent.nl2sql.schema;

import java.util.List;

public record SchemaDocument(List<TableDef> tables, List<RelationDef> relations) {
}

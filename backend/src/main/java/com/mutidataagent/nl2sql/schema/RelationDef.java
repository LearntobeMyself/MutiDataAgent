package com.mutidataagent.nl2sql.schema;

public record RelationDef(String fromTable, String fromColumn, String toTable, String toColumn) {
}

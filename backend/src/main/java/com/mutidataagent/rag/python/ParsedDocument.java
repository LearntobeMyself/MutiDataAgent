package com.mutidataagent.rag.python;

import java.util.List;

public record ParsedDocument(String documentName, int pageCount, List<ParsedPage> pages) {
}
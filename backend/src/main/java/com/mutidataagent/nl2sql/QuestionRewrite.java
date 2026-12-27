package com.mutidataagent.nl2sql;

import java.util.List;

public record QuestionRewrite(String original, String rewritten, List<String> replacements) {
}

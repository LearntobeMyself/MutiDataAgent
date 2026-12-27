package com.mutidataagent.testing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;

public final class ResultMeta {

    private ResultMeta() {
    }

    public static void stamp(ObjectNode report, JsonNode spec) {
        String split = spec != null && spec.hasNonNull("split") ? spec.get("split").asText() : "unspecified";
        stamp(report, split);
    }

    public static void stamp(ObjectNode report, String split) {
        report.put("split", split == null || split.isBlank() ? "unspecified" : split);
        report.put("model", "none");
        report.put("date", LocalDate.now(ZoneId.of("Asia/Shanghai")).toString());
        report.put("gitCommit", gitHead());
    }

    private static String gitHead() {
        try {
            Process process = new ProcessBuilder("git", "rev-parse", "HEAD")
                    .redirectErrorStream(true)
                    .start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            if (process.waitFor() == 0 && !output.isBlank() && !output.contains(" ")) {
                return output;
            }
        } catch (Exception ex) {
            Thread.currentThread().interrupt();
        }
        return "unknown";
    }
}

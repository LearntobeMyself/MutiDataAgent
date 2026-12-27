package com.mutidataagent.rag;

import java.util.regex.Pattern;

/**
 * A scan can store each English word as its own positioned run and omit the space
 * character. The stored chunk then contains one long letter run. A normal English
 * word in this knowledge base stays under 20 letters.
 */
final class GluedLatinRun {

    private static final Pattern RUN = Pattern.compile("[A-Za-z]{20,}");

    private GluedLatinRun() {
    }

    static boolean contains(String content) {
        return content != null && RUN.matcher(content).find();
    }
}

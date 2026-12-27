package com.mutidataagent.ask;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Keeps one conversation on one id. A repeated client id such as MS-01 is kept.
 * A generic word with no digit, such as "test", is not a storage key.
 */
public final class SessionIds {

    private static final Pattern UUID_ID = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Pattern ID = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_-]{3,79}$");

    private SessionIds() {
    }

    public static boolean accepts(String sessionId) {
        if (sessionId == null) {
            return false;
        }
        if (UUID_ID.matcher(sessionId).matches()) {
            return true;
        }
        if (!ID.matcher(sessionId).matches()) {
            return false;
        }
        boolean digit = false;
        boolean letter = false;
        for (int i = 0; i < sessionId.length(); i++) {
            char c = sessionId.charAt(i);
            if (Character.isDigit(c)) {
                digit = true;
            }
            if (Character.isLetter(c)) {
                letter = true;
            }
        }
        return digit && letter;
    }

    public static String newId() {
        return UUID.randomUUID().toString();
    }
}

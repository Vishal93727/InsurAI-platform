package com.insurai.platform.core.identity.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** What a new password has to satisfy. Length matters most, so it is the main requirement. */
public final class PasswordPolicy {

    public static final int MIN_LENGTH = 10;
    public static final int MAX_LENGTH = 72; // BCrypt silently ignores anything beyond 72 bytes

    private static final Set<String> COMMON = Set.of("password123", "password1234", "1234567890", "qwerty12345",
            "welcome12345", "admin123456", "letmein12345", "iloveyou123");

    private PasswordPolicy() {
    }

    public static List<String> problems(String password, String email) {
        List<String> out = new ArrayList<>();
        if (password == null || password.isEmpty()) {
            out.add("a password is required");
            return out;
        }
        if (password.length() < MIN_LENGTH) {
            out.add("must be at least " + MIN_LENGTH + " characters");
        }
        if (password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_LENGTH) {
            out.add("must be at most " + MAX_LENGTH + " bytes");
        }
        if (password.chars().noneMatch(Character::isUpperCase) || password.chars().noneMatch(Character::isLowerCase)
                || password.chars().noneMatch(Character::isDigit)) {
            out.add("must mix upper-case letters, lower-case letters and digits");
        }
        String lower = password.toLowerCase(Locale.ROOT);
        if (COMMON.contains(lower)) {
            out.add("is too common");
        }
        if (email != null && email.contains("@")) {
            String local = email.substring(0, email.indexOf('@')).toLowerCase(Locale.ROOT);
            if (local.length() >= 4 && lower.contains(local)) {
                out.add("must not contain the part of your e-mail before the @");
            }
        }
        return out;
    }
}

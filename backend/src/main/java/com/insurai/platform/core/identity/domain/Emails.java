package com.insurai.platform.core.identity.domain;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/** E-mail is the login name, so it is normalised once, here: trimmed and lower-cased. */
public final class Emails {

    private static final Pattern SHAPE = Pattern.compile("[a-z0-9._%+\\-]+@[a-z0-9\\-]+(?:\\.[a-z0-9\\-]+)*\\.[a-z]{2,}");

    private Emails() {
    }

    public static Optional<String> normalise(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String e = raw.strip().toLowerCase(Locale.ROOT);
        return e.length() <= 254 && SHAPE.matcher(e).matches() ? Optional.of(e) : Optional.empty();
    }
}

package com.insurai.platform.core.ai.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.ResolverStyle;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** Reads the dates and amounts that appear on Indian medical paperwork. Day-first, rupees, lakh grouping. */
public final class Parsing {

    private static final List<DateTimeFormatter> DATES = List.of(
            f("uuuu-MM-dd"), f("dd-MM-uuuu"), f("d-M-uuuu"), f("dd/MM/uuuu"), f("d/M/uuuu"), f("dd.MM.uuuu"),
            f("d.M.uuuu"), f("d MMM uuuu"), f("d MMMM uuuu"), f("MMM d uuuu"), f("MMMM d uuuu"));

    private Parsing() {
    }

    private static DateTimeFormatter f(String pattern) {
        return new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern)
                .toFormatter(Locale.ENGLISH).withResolverStyle(ResolverStyle.STRICT);
    }

    /** Day-first ("12/10/2026" is 12 October). Ordinals and stray punctuation are tolerated. */
    public static Optional<LocalDate> date(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String t = raw.strip().replaceAll("(?i)(\\d)(st|nd|rd|th)\\b", "$1").replace(",", " ").replaceAll("\\.$", "")
                .replaceAll("\\s+", " ");
        for (DateTimeFormatter fmt : DATES) {
            try {
                return Optional.of(LocalDate.parse(t, fmt));
            } catch (RuntimeException ignored) {
                // try the next format
            }
        }
        return Optional.empty();
    }

    /** "INR 45,000.50", "Rs. 4,50,000/-", "₹45000" to minor units. Rejects anything that is not a plain amount. */
    public static Optional<Long> amountMinor(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String t = raw.strip().toLowerCase(Locale.ROOT).replaceAll("inr|rupees?|rs\\.?|₹|/-|\\s", "").replace(",", "");
        if (!t.matches("\\d{1,12}(\\.\\d{1,2})?")) {
            return Optional.empty();
        }
        return Optional.of(new BigDecimal(t).movePointRight(2).longValueExact());
    }

    /** Lower-case letters and digits only, for comparing text regardless of spacing and punctuation. */
    public static String squash(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }
}

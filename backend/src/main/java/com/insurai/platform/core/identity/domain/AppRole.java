package com.insurai.platform.core.identity.domain;

import java.util.Locale;
import java.util.Optional;

/** The four roles of the claims platform. */
public enum AppRole {
    POLICYHOLDER, CLAIMS_OFFICER, FRAUD_INVESTIGATOR, ADMIN;

    public static Optional<AppRole> parse(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(valueOf(raw.strip().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** Anyone may register as a policyholder; staff accounts are created by an administrator. */
    public boolean selfRegistrable() {
        return this == POLICYHOLDER;
    }
}

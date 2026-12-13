package com.insurai.platform.core.identity.domain;

import java.time.Duration;
import java.time.Instant;

/** After a run of wrong passwords the account locks for a while: it makes guessing impractical without a captcha. */
public final class LoginThrottle {

    public static final int MAX_FAILURES = 5;
    public static final Duration LOCK = Duration.ofMinutes(15);

    public record State(int failedAttempts, Instant lockedUntil) {
    }

    private LoginThrottle() {
    }

    public static boolean isLocked(Instant lockedUntil, Instant now) {
        return lockedUntil != null && lockedUntil.isAfter(now);
    }

    public static State onFailure(int failedAttempts, Instant lockedUntil, Instant now) {
        // A lock that has run out starts counting again from one.
        int previous = (lockedUntil != null && !lockedUntil.isAfter(now)) ? 0 : failedAttempts;
        int failures = previous + 1;
        return failures >= MAX_FAILURES ? new State(0, now.plus(LOCK)) : new State(failures, null);
    }

    public static State onSuccess() {
        return new State(0, null);
    }
}

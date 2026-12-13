package com.insurai.platform.core.identity.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class IdentityDomainTest {

    private static final Instant NOW = Instant.parse("2026-11-22T10:00:00Z");

    @Test
    @DisplayName("roles parse in any case, and only policyholders can register themselves")
    void roles() {
        assertEquals(Optional.of(AppRole.CLAIMS_OFFICER), AppRole.parse(" claims_officer "));
        assertTrue(AppRole.parse("superuser").isEmpty());
        assertTrue(AppRole.parse(null).isEmpty());
        assertTrue(AppRole.POLICYHOLDER.selfRegistrable());
        for (AppRole r : new AppRole[] {AppRole.CLAIMS_OFFICER, AppRole.FRAUD_INVESTIGATOR, AppRole.ADMIN}) {
            assertFalse(r.selfRegistrable(), r.name());
        }
    }

    @Test
    @DisplayName("a strong password passes")
    void strongPassword() {
        assertTrue(PasswordPolicy.problems("Tr1cky-Horse-Battery", "rahul@example.test").isEmpty());
    }

    @Test
    @DisplayName("short, single-case, digit-free, common and e-mail-derived passwords are rejected, with reasons")
    void weakPasswords() {
        assertTrue(PasswordPolicy.problems("Short1a", "a@example.test").get(0).contains("at least 10"));
        assertFalse(PasswordPolicy.problems("alllowercaseletters", "a@example.test").isEmpty());
        assertFalse(PasswordPolicy.problems("NoDigitsHereAtAll", "a@example.test").isEmpty());
        assertTrue(PasswordPolicy.problems("Password123", "a@example.test").contains("is too common"),
                "case does not rescue a common password");
        assertTrue(PasswordPolicy.problems("password123", "a@example.test").contains("is too common"));
        assertTrue(PasswordPolicy.problems("RahulSharma99X", "rahulsharma@example.test")
                .contains("must not contain the part of your e-mail before the @"));
        assertEquals(1, PasswordPolicy.problems(null, null).size());
        assertTrue(PasswordPolicy.problems("A1" + "b".repeat(80), null).stream().anyMatch(p -> p.contains("at most 72")));
    }

    @Test
    @DisplayName("five wrong passwords in a row lock the account for fifteen minutes")
    void lockout() {
        LoginThrottle.State s = new LoginThrottle.State(0, null);
        for (int i = 1; i <= 4; i++) {
            s = LoginThrottle.onFailure(s.failedAttempts(), s.lockedUntil(), NOW);
            assertEquals(i, s.failedAttempts());
            assertFalse(LoginThrottle.isLocked(s.lockedUntil(), NOW));
        }
        s = LoginThrottle.onFailure(s.failedAttempts(), s.lockedUntil(), NOW);
        assertTrue(LoginThrottle.isLocked(s.lockedUntil(), NOW));
        assertEquals(NOW.plus(Duration.ofMinutes(15)), s.lockedUntil());
        assertEquals(0, s.failedAttempts());
        assertTrue(LoginThrottle.isLocked(s.lockedUntil(), NOW.plus(Duration.ofMinutes(14))));
        assertFalse(LoginThrottle.isLocked(s.lockedUntil(), NOW.plus(Duration.ofMinutes(16))));
    }

    @Test
    @DisplayName("once a lock has expired, counting starts again; a success clears everything")
    void lockExpiryAndSuccess() {
        var afterLock = LoginThrottle.onFailure(0, NOW.minusSeconds(1), NOW);
        assertEquals(1, afterLock.failedAttempts());
        assertNull(afterLock.lockedUntil());
        assertEquals(new LoginThrottle.State(0, null), LoginThrottle.onSuccess());
    }

    @Test
    @DisplayName("e-mail addresses are trimmed, lower-cased and checked")
    void emails() {
        assertEquals(Optional.of("rahul.sharma@example.test"), Emails.normalise("  Rahul.Sharma@Example.TEST "));
        for (String bad : new String[] {"", "no-at-sign", "a@b", "a@@b.com", "two words@example.com", "x@y.c"}) {
            assertTrue(Emails.normalise(bad).isEmpty(), bad);
        }
        assertTrue(Emails.normalise(null).isEmpty());
    }
}

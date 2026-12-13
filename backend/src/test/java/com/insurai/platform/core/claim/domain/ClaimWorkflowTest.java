package com.insurai.platform.core.claim.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.insurai.platform.core.claim.domain.RoutingPolicy.Band;
import com.insurai.platform.core.shared.domain.DomainConflictException;

/** The review workflow added on top of the claim lifecycle: asking for information, and clearing an investigation. */
class ClaimWorkflowTest {

    private static Claim claim(ClaimStatus status) {
        return new Claim(UUID.randomUUID(), "CLM-2026-000001", UUID.randomUUID(), "HOSPITALISATION", 1L,
                Instant.parse("2026-10-12T08:00:00Z"), Instant.parse("2026-10-20T10:00:00Z"), 4_500_000L, 4_000_000L,
                null, null, status, false, List.of(), 0.1, List.of(), null, null, "claim", 1,
                "holder@example.test", null, null, 0L);
    }

    // ------------------------------------------------------------------ the new edges

    @Test
    @DisplayName("an assessor or investigator can ask the claimant for information, and the answer returns it to assessment")
    void informationRoundTrip() {
        Claim waiting = claim(ClaimStatus.ASSESSMENT).needsInformation();
        assertEquals(ClaimStatus.NEEDS_INFORMATION, waiting.status());
        assertEquals(ClaimStatus.ASSESSMENT, waiting.informationProvided().status());
        assertEquals(ClaimStatus.NEEDS_INFORMATION, claim(ClaimStatus.INVESTIGATION).needsInformation().status());
    }

    @Test
    @DisplayName("a claim waiting for information is not open: nobody can assess it until the claimant answers")
    void waitingClaimIsNotOpen() {
        Claim waiting = claim(ClaimStatus.NEEDS_INFORMATION);
        assertFalse(waiting.status().open());
        assertThrows(DomainConflictException.class, () -> waiting.assessed(1_000_000L, "officer"));
        assertThrows(DomainConflictException.class, () -> waiting.investigate());
    }

    @Test
    @DisplayName("information can only be provided to a claim that asked for it")
    void provideOnlyWhenWaiting() {
        for (ClaimStatus s : new ClaimStatus[] {ClaimStatus.FNOL, ClaimStatus.ASSESSMENT, ClaimStatus.INVESTIGATION,
                ClaimStatus.APPROVED, ClaimStatus.SETTLED}) {
            assertThrows(DomainConflictException.class, () -> claim(s).informationProvided(), s.name());
        }
    }

    @Test
    @DisplayName("information cannot be requested on a claim that is not open, or one already waiting")
    void requestOnlyWhenOpen() {
        for (ClaimStatus s : new ClaimStatus[] {ClaimStatus.FNOL, ClaimStatus.TRIAGE, ClaimStatus.APPROVED,
                ClaimStatus.REJECTED, ClaimStatus.SETTLED, ClaimStatus.NEEDS_INFORMATION}) {
            assertThrows(DomainConflictException.class, () -> claim(s).needsInformation(), s.name());
        }
    }

    @Test
    @DisplayName("a cleared investigation returns the claim to the officer, and only from investigation")
    void clearedInvestigation() {
        assertEquals(ClaimStatus.ASSESSMENT, claim(ClaimStatus.INVESTIGATION).investigationCleared().status());
        assertThrows(DomainConflictException.class, () -> claim(ClaimStatus.ASSESSMENT).investigationCleared());
        assertThrows(DomainConflictException.class, () -> claim(ClaimStatus.APPROVED).investigationCleared());
    }

    @Test
    @DisplayName("an unanswered request can end in rejection, but there is still no path from it to money")
    void noShortcutFromWaiting() {
        assertTrue(ClaimStatus.NEEDS_INFORMATION.canMoveTo(ClaimStatus.REJECTED));
        assertFalse(ClaimStatus.NEEDS_INFORMATION.canMoveTo(ClaimStatus.APPROVED));
        assertFalse(ClaimStatus.NEEDS_INFORMATION.canMoveTo(ClaimStatus.SETTLED));
        assertFalse(ClaimStatus.NEEDS_INFORMATION.canMoveTo(ClaimStatus.STP_APPROVED));
    }

    @Test
    @DisplayName("every state, including the new one, can still reach an end")
    void everyStateReachesAnEnd() {
        for (ClaimStatus s : ClaimStatus.values()) {
            assertTrue(reaches(s, 0), s.name());
        }
    }

    private static boolean reaches(ClaimStatus s, int depth) {
        if (s.terminal()) {
            return true;
        }
        for (ClaimStatus n : ClaimStatus.values()) {
            if (s.canMoveTo(n) && depth < 12 && reaches(n, depth + 1)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ routing

    private static TriageResult stp() {
        return new TriageResult(true, false, 4_000_000L, List.of("all straight-through rules passed"));
    }

    private static TriageResult manual() {
        return new TriageResult(false, false, 4_000_000L, List.of("claimed amount is above the straight-through limit"));
    }

    @Test
    @DisplayName("with automatic approval off, a claim that would have been paid automatically goes to an officer")
    void humanDecidesWhenStpIsOff() {
        var r = RoutingPolicy.apply(stp(), Band.LOW, 0, false);
        assertFalse(r.stp());
        assertFalse(r.investigate());
        assertTrue(r.reasons().stream().anyMatch(x -> x.contains("a claims officer decides every claim")));
        assertFalse(r.reasons().contains("all straight-through rules passed"), "no longer true once overridden");
    }

    @Test
    @DisplayName("with automatic approval on, a low-risk claim that passed every rule still goes straight through")
    void lowRiskStpUnchangedWhenAllowed() {
        var r = RoutingPolicy.apply(stp(), Band.LOW, 5, true);
        assertTrue(r.stp());
        assertEquals(List.of("all straight-through rules passed"), r.reasons());
    }

    @Test
    @DisplayName("HIGH risk goes to the investigation queue, even if the triage rules would have paid it")
    void highRiskInvestigates() {
        for (boolean allowed : new boolean[] {true, false}) {
            var r = RoutingPolicy.apply(stp(), Band.HIGH, 75, allowed);
            assertFalse(r.stp());
            assertTrue(r.investigate());
            assertTrue(r.reasons().stream().anyMatch(x -> x.contains("high fraud risk (score 75/100)")));
        }
        assertTrue(RoutingPolicy.apply(manual(), Band.HIGH, 60, false).investigate());
    }

    @Test
    @DisplayName("a claim already marked for investigation is not given a second, duplicate reason")
    void noDuplicateInvestigationReason() {
        var already = new TriageResult(false, true, 100L, List.of("graph score high"));
        var r = RoutingPolicy.apply(already, Band.HIGH, 80, false);
        assertTrue(r.investigate());
        assertEquals(List.of("graph score high"), r.reasons());
    }

    @Test
    @DisplayName("MEDIUM risk is never straight-through and carries a note for the officer")
    void mediumRisk() {
        var r = RoutingPolicy.apply(stp(), Band.MEDIUM, 40, true);
        assertFalse(r.stp());
        assertFalse(r.investigate());
        assertTrue(r.reasons().stream().anyMatch(x -> x.contains("medium fraud risk (score 40/100)")));
        assertTrue(RoutingPolicy.apply(manual(), Band.MEDIUM, 35, false).reasons().size() == 2);
    }

    @Test
    @DisplayName("a risk score never rejects: the reserve (what could be paid) is untouched")
    void riskNeverChangesTheMoney() {
        for (Band b : Band.values()) {
            assertEquals(4_000_000L, RoutingPolicy.apply(stp(), b, 99, false).reserveMinor());
        }
    }

    @Test
    @DisplayName("LOW risk leaves a manual claim exactly as the triage rules left it")
    void lowRiskLeavesManualAlone() {
        var r = RoutingPolicy.apply(manual(), Band.LOW, 0, false);
        assertEquals(manual(), r);
    }
}

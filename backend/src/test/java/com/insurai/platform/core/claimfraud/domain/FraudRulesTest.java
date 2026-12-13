package com.insurai.platform.core.claimfraud.domain;

import static com.insurai.platform.core.claimfraud.domain.TestFacts.facts;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Every rule on its own, with the thresholds from its defaults. */
class FraudRulesTest {

    private static RuleConfig cfg(FraudRule r) {
        return new RuleConfig(r.code(), 10, true, r.defaultParams());
    }

    private static Optional<FraudRule.Hit> run(FraudRule r, ClaimFacts f) {
        return r.evaluate(f, cfg(r));
    }

    // ------------------------------------------------------------------ duplicate document

    @Test
    @DisplayName("a byte-identical file on another claim fires, and names that claim")
    void duplicateFileFires() {
        var hit = run(new DuplicateDocumentRule(), facts().duplicateFile("bill.pdf", "CLM-2026-000012").build());
        assertTrue(hit.isPresent());
        assertTrue(hit.get().explanation().contains("CLM-2026-000012"));
        assertTrue(hit.get().explanation().contains("bill.pdf"));
        assertEquals(64, hit.get().evidence().get("sha256:bill.pdf").length());
    }

    @Test
    @DisplayName("the same invoice number from the same hospital on another claim fires even if the file differs")
    void duplicateInvoiceFires() {
        var hit = run(new DuplicateDocumentRule(), facts().duplicateInvoice("INV-2026-001", "CLM-2026-000007").build());
        assertTrue(hit.isPresent());
        assertTrue(hit.get().explanation().contains("INV-2026-001"));
        assertTrue(hit.get().explanation().contains("ABC Hospital"));
    }

    @Test
    @DisplayName("fresh documents do not fire")
    void freshDocumentsDoNotFire() {
        assertTrue(run(new DuplicateDocumentRule(), facts().invoice("INV-1", 4_500_000L, "2026-10-12", true).build())
                .isEmpty());
    }

    // ------------------------------------------------------------------ repeated claims

    @Test
    @DisplayName("another claim inside the window fires; one outside it does not")
    void repeatedClaimsWindow() {
        var rule = new RepeatedClaimsRule();
        assertTrue(run(rule, facts().prior("CLM-A", 100, "2026-10-01T00:00:00Z").build()).isPresent());
        assertTrue(run(rule, facts().prior("CLM-A", 100, "2026-09-01T00:00:00Z").build()).isEmpty(),
                "50 days earlier is outside a 30 day window");
    }

    @Test
    @DisplayName("the threshold is configurable: two prior claims required")
    void repeatedClaimsThreshold() {
        var rule = new RepeatedClaimsRule();
        var f = facts().prior("CLM-A", 100, "2026-10-01T00:00:00Z").build();
        assertTrue(rule.evaluate(f, new RuleConfig(rule.code(), 20, true, Map.of("minPriorClaims", "2"))).isEmpty());
        var two = facts().prior("CLM-A", 100, "2026-10-01T00:00:00Z").prior("CLM-B", 100, "2026-10-05T00:00:00Z")
                .build();
        var hit = rule.evaluate(two, new RuleConfig(rule.code(), 20, true, Map.of("minPriorClaims", "2")));
        assertTrue(hit.isPresent());
        assertTrue(hit.get().explanation().startsWith("2 other claim(s)"));
    }

    // ------------------------------------------------------------------ unusual amount

    @Test
    @DisplayName("an amount well above the policyholder's own average fires")
    void unusualAgainstHistory() {
        var f = facts().claimed(4_500_000).prior("A", 1_000_000, "2026-01-01T00:00:00Z")
                .prior("B", 1_200_000, "2026-03-01T00:00:00Z").build();
        var hit = run(new UnusualAmountRule(), f);
        assertTrue(hit.isPresent());
        assertTrue(hit.get().explanation().contains("average"));
    }

    @Test
    @DisplayName("an amount in line with history does not fire")
    void ordinaryAmountDoesNotFire() {
        var f = facts().claimed(1_500_000).prior("A", 1_000_000, "2026-01-01T00:00:00Z")
                .prior("B", 1_200_000, "2026-03-01T00:00:00Z").build();
        assertTrue(run(new UnusualAmountRule(), f).isEmpty());
    }

    @Test
    @DisplayName("with no history, a claim for nearly the whole coverage limit fires")
    void unusualAgainstCoverage() {
        var hit = run(new UnusualAmountRule(), facts().claimed(95_000_000).build());
        assertTrue(hit.isPresent());
        assertTrue(hit.get().explanation().contains("coverage limit"));
    }

    @Test
    @DisplayName("with too little history and a modest amount, it stays quiet")
    void sparseHistoryIsNotEnough() {
        assertTrue(run(new UnusualAmountRule(), facts().claimed(4_500_000).prior("A", 100, "2026-01-01T00:00:00Z")
                .build()).isEmpty());
    }

    // ------------------------------------------------------------------ invoice inconsistency

    @Test
    @DisplayName("a claim larger than the verified invoices fires")
    void claimExceedsInvoices() {
        var hit = run(new InvoiceInconsistencyRule(),
                facts().claimed(4_500_000).invoice("INV-1", 4_000_000L, "2026-10-12", true).build());
        assertTrue(hit.isPresent());
        assertTrue(hit.get().explanation().contains("INR 45,000.00"));
        assertTrue(hit.get().explanation().contains("INR 40,000.00"));
    }

    @Test
    @DisplayName("a partial claim (less than the bill) is normal")
    void partialClaimIsFine() {
        assertTrue(run(new InvoiceInconsistencyRule(),
                facts().claimed(3_000_000).invoice("INV-1", 4_000_000L, "2026-10-12", true).build()).isEmpty());
    }

    @Test
    @DisplayName("a difference inside the tolerance is ignored")
    void toleranceIsHonoured() {
        assertTrue(run(new InvoiceInconsistencyRule(),
                facts().claimed(4_100_000).invoice("INV-1", 4_000_000L, "2026-10-12", true).build()).isEmpty());
    }

    @Test
    @DisplayName("a bill dated before the treatment, or long after it, fires")
    void billDatesOutsideTreatment() {
        var rule = new InvoiceInconsistencyRule();
        assertTrue(run(rule, facts().invoice("INV-1", 4_500_000L, "2026-09-20", true).build()).isPresent());
        assertTrue(run(rule, facts().invoice("INV-1", 4_500_000L, "2026-12-30", true).build()).isPresent());
        assertTrue(run(rule, facts().invoice("INV-1", 4_500_000L, "2026-10-13", true).build()).isEmpty());
    }

    @Test
    @DisplayName("unverified extractions are ignored by default, but counted if the rule is told to trust them")
    void verifiedOnlyByDefault() {
        var rule = new InvoiceInconsistencyRule();
        var f = facts().claimed(9_000_000).invoice("INV-1", 4_000_000L, "2026-10-12", false).build();
        assertTrue(rule.evaluate(f, new RuleConfig(rule.code(), 15, true, rule.defaultParams())).isEmpty());
        assertTrue(rule.evaluate(f, new RuleConfig(rule.code(), 15, true, Map.of("requireVerified", "false")))
                .isPresent());
    }

    @Test
    @DisplayName("no invoices, nothing to compare")
    void noInvoices() {
        assertTrue(run(new InvoiceInconsistencyRule(), facts().build()).isEmpty());
    }

    // ------------------------------------------------------------------ submission pattern

    @Test
    @DisplayName("three claims in a day fire")
    void burstFires() {
        var f = facts().submitted("2026-10-20T08:00:00Z").submitted("2026-10-19T23:00:00Z").build();
        var hit = run(new SuspiciousSubmissionPatternRule(), f);
        assertTrue(hit.isPresent());
        assertTrue(hit.get().explanation().contains("3 claims"));
    }

    @Test
    @DisplayName("two claims in a day do not")
    void twoIsNotABurst() {
        assertTrue(run(new SuspiciousSubmissionPatternRule(), facts().submitted("2026-10-20T08:00:00Z").build())
                .isEmpty());
    }

    @Test
    @DisplayName("a claim days after the policy started fires")
    void earlyClaimFires() {
        var f = new TestFacts();
        f.policyStart = java.time.Instant.parse("2026-10-18T00:00:00Z");
        var hit = run(new SuspiciousSubmissionPatternRule(), f.build());
        assertTrue(hit.isPresent());
        assertTrue(hit.get().explanation().contains("after the policy started"));
    }

    // ------------------------------------------------------------------ config

    @Test
    @DisplayName("rule configuration is validated")
    void configValidation() {
        assertThrows(IllegalArgumentException.class, () -> new RuleConfig("bad code", 10, true, Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new RuleConfig("OK_CODE", 101, true, Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new RuleConfig("OK_CODE", -1, true, Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new RuleConfig("OK_CODE", 5, true, Map.of("n", "x")).intParam("n", 1));
        assertFalse(new RuleConfig("OK_CODE", 5, true, Map.of()).boolParam("flag", false));
    }

    @Test
    @DisplayName("two rules cannot share a code")
    void registryRejectsDuplicates() {
        assertThrows(IllegalArgumentException.class,
                () -> new FraudRuleRegistry(java.util.List.of(new DuplicateDocumentRule(), new DuplicateDocumentRule())));
        assertEquals(5, FraudRuleRegistry.standard().all().size());
    }
}

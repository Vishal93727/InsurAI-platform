package com.insurai.platform.core.claimfraud.domain;

import static com.insurai.platform.core.claimfraud.domain.TestFacts.NOW;
import static com.insurai.platform.core.claimfraud.domain.TestFacts.facts;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class FraudEngineTest {

    private final FraudRuleRegistry registry = FraudRuleRegistry.standard();
    private final FraudEngine engine = new FraudEngine(registry);
    private final RuleSet initial = RuleSet.initial(registry);

    @Test
    @DisplayName("the plan's worked example: duplicate invoice 40 + repeated claims 20 + unusual amount 15 = 75, HIGH")
    void planExample() {
        var f = facts().claimed(4_500_000)
                .duplicateInvoice("INV-2026-001", "CLM-2026-000012")
                .prior("CLM-2026-000020", 1_000_000, "2026-10-05T00:00:00Z")
                .prior("CLM-2026-000021", 1_200_000, "2026-10-10T00:00:00Z")
                .build();

        var result = engine.evaluate(f, initial, NOW);

        assertEquals(75, result.score());
        assertEquals(RiskLevel.HIGH, result.level());
        assertEquals(List.of("DUPLICATE_DOCUMENT", "REPEATED_CLAIMS_30D", "UNUSUAL_AMOUNT"),
                result.signals().stream().map(FraudSignal::ruleCode).toList());
        assertEquals(List.of(40, 20, 15), result.signals().stream().map(FraudSignal::weight).toList());
        for (FraudSignal s : result.signals()) {
            assertTrue(!s.explanation().isBlank(), "every signal says why");
        }
        assertEquals(1, result.ruleSetVersion());
        assertEquals(NOW, result.evaluatedAt());
    }

    @Test
    @DisplayName("a clean claim scores 0 and is LOW")
    void cleanClaim() {
        var result = engine.evaluate(facts().build(), initial, NOW);
        assertEquals(0, result.score());
        assertEquals(RiskLevel.LOW, result.level());
        assertTrue(result.signals().isEmpty());
    }

    @Test
    @DisplayName("the score is capped at 100 however much fires")
    void scoreIsClamped() {
        var heavy = new RuleSet(3, initial.rules().stream()
                .map(r -> new RuleConfig(r.code(), 60, true, r.params())).toList());
        var f = facts().claimed(95_000_000).duplicateInvoice("INV-1", "CLM-1")
                .prior("A", 1, "2026-10-10T00:00:00Z").build();
        var result = engine.evaluate(f, heavy, NOW);
        assertEquals(100, result.score());
        assertEquals(RiskLevel.HIGH, result.level());
        assertEquals(3, result.ruleSetVersion());
    }

    @Test
    @DisplayName("weights come from configuration, not from the rule")
    void weightsAreConfigured() {
        var f = facts().duplicateFile("bill.pdf", "CLM-1").build();
        assertEquals(40, engine.evaluate(f, initial, NOW).score());
        var tuned = new RuleSet(2, initial.rules().stream().map(r -> r.code().equals("DUPLICATE_DOCUMENT")
                ? new RuleConfig(r.code(), 65, true, r.params()) : r).toList());
        var result = engine.evaluate(f, tuned, NOW);
        assertEquals(65, result.score());
        assertEquals(RiskLevel.HIGH, result.level());
        assertEquals(2, result.ruleSetVersion());
    }

    @Test
    @DisplayName("a disabled rule contributes nothing and is reported as skipped")
    void disabledRule() {
        var off = new RuleSet(2, initial.rules().stream().map(r -> r.code().equals("DUPLICATE_DOCUMENT")
                ? new RuleConfig(r.code(), r.weight(), false, r.params()) : r).toList());
        var result = engine.evaluate(facts().duplicateFile("bill.pdf", "CLM-1").build(), off, NOW);
        assertEquals(0, result.score());
        assertEquals(List.of("DUPLICATE_DOCUMENT: disabled"), result.skipped());
    }

    @Test
    @DisplayName("a configured rule with no implementation is skipped, not fatal")
    void unknownRule() {
        var withGhost = new RuleSet(2, java.util.stream.Stream.concat(initial.rules().stream(),
                java.util.stream.Stream.of(new RuleConfig("GHOST_RULE", 50, true, Map.of()))).toList());
        var result = engine.evaluate(facts().build(), withGhost, NOW);
        assertEquals(0, result.score());
        assertTrue(result.skipped().contains("GHOST_RULE: no implementation"));
    }

    @Test
    @DisplayName("a rule that blows up is isolated: the others still run and the claim is still scored")
    void failingRuleIsIsolated() {
        FraudRule broken = new FraudRule() {
            public String code() { return "BROKEN_RULE"; }
            public String title() { return "broken"; }
            public String description() { return "always throws"; }
            public Map<String, String> defaultParams() { return Map.of(); }
            public Optional<Hit> evaluate(ClaimFacts f, RuleConfig c) { throw new IllegalStateException("boom"); }
        };
        var reg = new FraudRuleRegistry(List.of(broken, new DuplicateDocumentRule()));
        var set = new RuleSet(1, List.of(new RuleConfig("BROKEN_RULE", 30, true, Map.of()),
                new RuleConfig("DUPLICATE_DOCUMENT", 40, true, Map.of())));
        var result = new FraudEngine(reg).evaluate(facts().duplicateFile("bill.pdf", "CLM-1").build(), set, NOW);
        assertEquals(40, result.score());
        assertEquals(List.of("BROKEN_RULE: failed (boom)"), result.skipped());
    }

    @Test
    @DisplayName("bad parameters on one rule are reported, not thrown")
    void badParametersAreReported() {
        var bad = new RuleSet(2, List.of(new RuleConfig("REPEATED_CLAIMS_30D", 20, true, Map.of("windowDays", "abc"))));
        var result = engine.evaluate(facts().prior("A", 1, "2026-10-10T00:00:00Z").build(), bad, NOW);
        assertEquals(0, result.score());
        assertTrue(result.skipped().get(0).startsWith("REPEATED_CLAIMS_30D: failed"));
    }

    @Test
    @DisplayName("the same facts and rule set always give the same answer")
    void deterministic() {
        var f = facts().duplicateInvoice("INV-1", "CLM-1").prior("A", 100, "2026-10-10T00:00:00Z").build();
        assertEquals(engine.evaluate(f, initial, NOW), engine.evaluate(f, initial, NOW));
    }

    @Test
    @DisplayName("risk bands: 0-29 LOW, 30-59 MEDIUM, 60-100 HIGH")
    void bands() {
        assertEquals(RiskLevel.LOW, RiskLevel.of(0));
        assertEquals(RiskLevel.LOW, RiskLevel.of(29));
        assertEquals(RiskLevel.MEDIUM, RiskLevel.of(30));
        assertEquals(RiskLevel.MEDIUM, RiskLevel.of(59));
        assertEquals(RiskLevel.HIGH, RiskLevel.of(60));
        assertEquals(RiskLevel.HIGH, RiskLevel.of(100));
        assertThrows(IllegalArgumentException.class, () -> RiskLevel.of(101));
        assertThrows(IllegalArgumentException.class, () -> RiskLevel.of(-1));
    }

    @Test
    @DisplayName("the initial rule set carries the plan's weights and is valid")
    void initialRuleSet() {
        assertEquals(5, initial.rules().size());
        assertEquals(100, initial.rules().stream().mapToInt(RuleConfig::weight).sum());
        assertNotNull(initial.rules().get(0).params());
        assertEquals(40, initial.rules().stream().filter(r -> r.code().equals("DUPLICATE_DOCUMENT")).findFirst().get()
                .weight());
    }
}

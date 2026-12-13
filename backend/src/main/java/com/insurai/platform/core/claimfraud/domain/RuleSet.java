package com.insurai.platform.core.claimfraud.domain;

import java.util.List;
import java.util.Map;

/**
 * The configuration an evaluation ran under. {@code version} increases whenever an administrator changes a
 * rule, and every stored evaluation records the version and a snapshot, so a past score can always be explained
 * with the rules that produced it.
 */
public record RuleSet(int version, List<RuleConfig> rules) {

    /** Initial weights: duplicate document 40, repeated claims 20, unusual amount 15, inconsistency 15, pattern 10. */
    private static final Map<String, Integer> INITIAL_WEIGHTS = Map.of(
            DuplicateDocumentRule.CODE, 40,
            RepeatedClaimsRule.CODE, 20,
            UnusualAmountRule.CODE, 15,
            InvoiceInconsistencyRule.CODE, 15,
            SuspiciousSubmissionPatternRule.CODE, 10);

    public RuleSet {
        if (version < 1) {
            throw new IllegalArgumentException("rule set version starts at 1");
        }
        rules = List.copyOf(rules);
    }

    public static RuleSet initial(FraudRuleRegistry registry) {
        return new RuleSet(1, registry.all().stream()
                .map(r -> new RuleConfig(r.code(), INITIAL_WEIGHTS.getOrDefault(r.code(), 10), true, r.defaultParams()))
                .toList());
    }
}

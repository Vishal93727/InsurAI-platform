package com.insurai.platform.core.claimfraud.domain;

import java.util.Map;
import java.util.Optional;

/**
 * Strategy: one independent, deterministic check. A rule only says whether it fired and why; the weight comes
 * from configuration, so tuning the business never means touching a rule and adding a rule never means touching
 * the engine.
 */
public interface FraudRule {

    String code();

    String title();

    String description();

    /** The thresholds this rule understands, with defaults, so the admin screen and the seed data agree. */
    Map<String, String> defaultParams();

    Optional<Hit> evaluate(ClaimFacts facts, RuleConfig config);

    record Hit(String explanation, Map<String, String> evidence) {
        public Hit {
            evidence = evidence == null ? Map.of() : Map.copyOf(evidence);
        }
    }
}

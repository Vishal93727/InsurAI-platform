package com.insurai.platform.core.claimfraud.domain;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Runs every enabled rule and adds up the weights of the ones that fired: {@code min(100, sum)}. Deterministic:
 * the same facts and rule set always give the same result, and nothing here calls a model.
 *
 * <p>A rule that is switched off, has no implementation, or fails (bad parameters, say) is recorded in
 * {@code skipped} rather than hiding the others or failing the claim. A broken rule must never stop claims.
 */
public final class FraudEngine {

    private final FraudRuleRegistry registry;

    public FraudEngine(FraudRuleRegistry registry) {
        this.registry = registry;
    }

    public Evaluation evaluate(ClaimFacts facts, RuleSet ruleSet, Instant at) {
        List<FraudSignal> signals = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (RuleConfig config : ruleSet.rules()) {
            if (!config.enabled()) {
                skipped.add(config.code() + ": disabled");
                continue;
            }
            Optional<FraudRule> rule = registry.find(config.code());
            if (rule.isEmpty()) {
                skipped.add(config.code() + ": no implementation");
                continue;
            }
            try {
                rule.get().evaluate(facts, config).ifPresent(hit -> signals.add(
                        new FraudSignal(config.code(), config.weight(), hit.explanation(), hit.evidence())));
            } catch (RuntimeException e) {
                skipped.add(config.code() + ": failed (" + e.getMessage() + ")");
            }
        }
        int score = Math.min(100, signals.stream().mapToInt(FraudSignal::weight).sum());
        return new Evaluation(score, RiskLevel.of(score), signals, skipped, ruleSet.version(), at);
    }

    public record Evaluation(int score, RiskLevel level, List<FraudSignal> signals, List<String> skipped,
                             int ruleSetVersion, Instant evaluatedAt) {
        public Evaluation {
            signals = List.copyOf(signals);
            skipped = List.copyOf(skipped);
        }
    }
}

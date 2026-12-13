package com.insurai.platform.core.claimfraud.domain;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * An amount that doesn't fit. With enough history, compares against the policyholder's own average; without it,
 * flags a claim that uses almost the whole coverage limit. Parameters: multiplier (3.0), minHistory (2),
 * coverageShare (0.9).
 */
public final class UnusualAmountRule implements FraudRule {

    public static final String CODE = "UNUSUAL_AMOUNT";

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public String title() {
        return "Unusual claim amount";
    }

    @Override
    public String description() {
        return "The amount is far above this policyholder's history, or close to the whole coverage limit.";
    }

    @Override
    public Map<String, String> defaultParams() {
        return Map.of("multiplier", "3.0", "minHistory", "2", "coverageShare", "0.9");
    }

    @Override
    public Optional<Hit> evaluate(ClaimFacts facts, RuleConfig config) {
        double multiplier = config.doubleParam("multiplier", 3.0);
        int minHistory = config.intParam("minHistory", 2);
        double share = config.doubleParam("coverageShare", 0.9);
        List<ClaimFacts.PriorClaim> history = facts.priorClaims().stream()
                .filter(p -> !p.claimId().equals(facts.claimId())).toList();
        Map<String, String> evidence = new LinkedHashMap<>();
        evidence.put("claimedMinor", String.valueOf(facts.claimedMinor()));

        if (history.size() >= minHistory) {
            double mean = history.stream().mapToLong(ClaimFacts.PriorClaim::claimedMinor).average().orElse(0);
            if (mean > 0 && facts.claimedMinor() > multiplier * mean) {
                evidence.put("meanOfPriorMinor", String.valueOf(Math.round(mean)));
                evidence.put("priorClaimCount", String.valueOf(history.size()));
                return Optional.of(new Hit(String.format(Locale.ROOT,
                        "%s is %.1fx this policyholder's average of %s over %d earlier claims (threshold %.1fx)",
                        Text.money(facts.claimedMinor()), facts.claimedMinor() / mean, Text.money(Math.round(mean)),
                        history.size(), multiplier), evidence));
            }
        }
        if (facts.coverageLimitMinor() > 0 && facts.claimedMinor() >= share * facts.coverageLimitMinor()) {
            evidence.put("coverageLimitMinor", String.valueOf(facts.coverageLimitMinor()));
            return Optional.of(new Hit(String.format(Locale.ROOT,
                    "%s uses %.0f%% of the %s coverage limit (threshold %.0f%%)",
                    Text.money(facts.claimedMinor()), 100.0 * facts.claimedMinor() / facts.coverageLimitMinor(),
                    Text.money(facts.coverageLimitMinor()), share * 100), evidence));
        }
        return Optional.empty();
    }
}

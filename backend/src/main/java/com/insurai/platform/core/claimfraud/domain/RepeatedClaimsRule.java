package com.insurai.platform.core.claimfraud.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/** Several claims from one policyholder in a short window. Parameters: windowDays (30), minPriorClaims (1). */
public final class RepeatedClaimsRule implements FraudRule {

    public static final String CODE = "REPEATED_CLAIMS_30D";

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public String title() {
        return "Repeated claims within the window";
    }

    @Override
    public String description() {
        return "The policyholder reported other claims shortly before this one.";
    }

    @Override
    public Map<String, String> defaultParams() {
        return Map.of("windowDays", "30", "minPriorClaims", "1");
    }

    @Override
    public Optional<Hit> evaluate(ClaimFacts facts, RuleConfig config) {
        int window = config.intParam("windowDays", 30);
        int min = config.intParam("minPriorClaims", 1);
        Instant from = facts.reportedAt().minus(Duration.ofDays(window));
        List<ClaimFacts.PriorClaim> recent = facts.priorClaims().stream()
                .filter(p -> !p.claimId().equals(facts.claimId()))
                .filter(p -> !p.reportedAt().isBefore(from) && !p.reportedAt().isAfter(facts.reportedAt()))
                .toList();
        if (recent.isEmpty() || recent.size() < min) {
            return Optional.empty();
        }
        String numbers = recent.stream().map(ClaimFacts.PriorClaim::number).collect(Collectors.joining(", "));
        Map<String, String> evidence = new LinkedHashMap<>();
        evidence.put("windowDays", String.valueOf(window));
        evidence.put("priorClaims", numbers);
        return Optional.of(new Hit(recent.size() + " other claim(s) from this policyholder were reported in the "
                + window + " days before this one: " + numbers, evidence));
    }
}

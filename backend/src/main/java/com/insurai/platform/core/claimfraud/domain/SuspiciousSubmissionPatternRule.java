package com.insurai.platform.core.claimfraud.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;

/**
 * How the claim arrived, not what it says: a burst of submissions, or a claim right after the policy started.
 * Parameters: burstCount (3), burstHours (24), earlyDays (7).
 */
public final class SuspiciousSubmissionPatternRule implements FraudRule {

    public static final String CODE = "SUSPICIOUS_SUBMISSION_PATTERN";

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public String title() {
        return "Suspicious submission pattern";
    }

    @Override
    public String description() {
        return "A burst of submissions by the same policyholder, or a claim very soon after the policy began.";
    }

    @Override
    public Map<String, String> defaultParams() {
        return Map.of("burstCount", "3", "burstHours", "24", "earlyDays", "7");
    }

    @Override
    public Optional<Hit> evaluate(ClaimFacts facts, RuleConfig config) {
        int burstCount = config.intParam("burstCount", 3);
        int burstHours = config.intParam("burstHours", 24);
        int earlyDays = config.intParam("earlyDays", 7);
        Map<String, String> evidence = new LinkedHashMap<>();
        StringBuilder why = new StringBuilder();

        TreeSet<Instant> submissions = new TreeSet<>(facts.holderSubmissions());
        submissions.add(facts.reportedAt());
        Instant from = facts.reportedAt().minus(Duration.ofHours(burstHours));
        long inWindow = submissions.stream().filter(t -> !t.isBefore(from) && !t.isAfter(facts.reportedAt())).count();
        if (inWindow >= burstCount) {
            why.append(inWindow).append(" claims submitted by this policyholder within ").append(burstHours)
                    .append(" hours (threshold ").append(burstCount).append(")");
            evidence.put("submissionsInWindow", String.valueOf(inWindow));
        }
        if (facts.policyStart() != null) {
            Duration age = Duration.between(facts.policyStart(), facts.reportedAt());
            if (!age.isNegative() && age.compareTo(Duration.ofDays(earlyDays)) < 0) {
                if (why.length() > 0) {
                    why.append("; ");
                }
                why.append("reported ").append(age.toDays()).append(" day(s) after the policy started (threshold ")
                        .append(earlyDays).append(")");
                evidence.put("policyAgeDays", String.valueOf(age.toDays()));
            }
        }
        return why.length() == 0 ? Optional.empty() : Optional.of(new Hit(why.toString(), evidence));
    }
}

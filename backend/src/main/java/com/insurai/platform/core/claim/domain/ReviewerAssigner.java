package com.insurai.platform.core.claim.domain;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Who gets a claim: the eligible reviewer with the fewest open items, ties broken by name so the choice is stable
 * and explainable. The caller decides who is eligible (officers for review, investigators for investigation).
 */
public final class ReviewerAssigner {

    public record Candidate(String reviewer, int openItems) {
    }

    private ReviewerAssigner() {
    }

    public static Optional<Candidate> leastLoaded(List<Candidate> eligible) {
        return eligible.stream().min(Comparator.comparingInt(Candidate::openItems).thenComparing(Candidate::reviewer));
    }

    /**
     * Higher is more urgent: riskier first, then older first. A claim waiting on the claimant sorts last, because
     * nothing can be done with it until they answer.
     */
    public static long priority(RoutingPolicy.Band band, int riskScore, long ageHours, boolean waitingForClaimant) {
        long base = band == RoutingPolicy.Band.HIGH ? 3_000_000L : band == RoutingPolicy.Band.MEDIUM ? 2_000_000L : 1_000_000L;
        long score = base + riskScore * 1_000L + Math.min(ageHours, 999);
        return waitingForClaimant ? score - 5_000_000L : score;
    }
}

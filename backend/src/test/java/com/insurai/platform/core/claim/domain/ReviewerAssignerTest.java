package com.insurai.platform.core.claim.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.insurai.platform.core.claim.domain.ReviewerAssigner.Candidate;
import com.insurai.platform.core.claim.domain.RoutingPolicy.Band;

class ReviewerAssignerTest {

    @Test
    @DisplayName("the reviewer with the fewest open items gets the claim")
    void leastLoaded() {
        assertEquals("b@example.test", ReviewerAssigner.leastLoaded(List.of(new Candidate("a@example.test", 4),
                new Candidate("b@example.test", 1), new Candidate("c@example.test", 3))).get().reviewer());
    }

    @Test
    @DisplayName("ties are broken by name, so the choice is stable")
    void tiesAreStable() {
        assertEquals("a@example.test", ReviewerAssigner.leastLoaded(List.of(new Candidate("b@example.test", 2),
                new Candidate("a@example.test", 2))).get().reviewer());
    }

    @Test
    @DisplayName("nobody eligible means nobody assigned, not an error")
    void nobodyEligible() {
        assertTrue(ReviewerAssigner.leastLoaded(List.of()).isEmpty());
    }

    @Test
    @DisplayName("priority: riskier first, then older, and claims waiting on the claimant last")
    void priority() {
        long high = ReviewerAssigner.priority(Band.HIGH, 75, 2, false);
        long mediumOld = ReviewerAssigner.priority(Band.MEDIUM, 45, 500, false);
        long lowOld = ReviewerAssigner.priority(Band.LOW, 5, 900, false);
        assertTrue(high > mediumOld);
        assertTrue(mediumOld > lowOld);
        assertTrue(ReviewerAssigner.priority(Band.LOW, 5, 100, false) > ReviewerAssigner.priority(Band.LOW, 5, 10, false));
        assertTrue(ReviewerAssigner.priority(Band.HIGH, 99, 999, true) < lowOld, "waiting on the claimant sorts below everything");
    }
}

package com.insurai.platform.core.claim.domain;

import java.util.ArrayList;
import java.util.List;

/**
 * Where a triaged claim goes, once the fraud risk is known. Pure, so the rules that decide who handles a claim can
 * be read and tested in one place.
 *
 * <ul>
 *   <li><b>A person decides.</b> The triage rules can mark a claim straight-through (paid with no human). When that is
 *       switched off, which is the default, such a claim goes to an officer instead, with the reason recorded.</li>
 *   <li><b>HIGH risk</b> (score 60-100) goes to the fraud investigation queue.</li>
 *   <li><b>MEDIUM risk</b> (30-59) goes to an officer for additional verification, and is never straight-through.</li>
 *   <li><b>LOW risk</b> follows whatever the triage rules said.</li>
 * </ul>
 * A risk score never rejects a claim. It only decides who looks at it first.
 */
public final class RoutingPolicy {

    public enum Band { LOW, MEDIUM, HIGH }

    private RoutingPolicy() {
    }

    public static TriageResult apply(TriageResult triage, Band band, int riskScore, boolean straightThroughAllowed) {
        boolean stp = triage.stp();
        boolean investigate = triage.investigate();
        List<String> reasons = new ArrayList<>(triage.reasons());

        if (stp) {
            // "every rule passed" stops being true the moment we override the outcome, so drop it.
            reasons.clear();
        }
        if (stp && !straightThroughAllowed) {
            stp = false;
            reasons.add("automatic approval is switched off: a claims officer decides every claim");
        }
        if (band == Band.HIGH) {
            if (stp) {
                stp = false;
            }
            if (!investigate) {
                investigate = true;
                reasons.add("high fraud risk (score " + riskScore + "/100): referred to the fraud investigation queue");
            }
        } else if (band == Band.MEDIUM) {
            if (stp) {
                stp = false;
            }
            reasons.add("medium fraud risk (score " + riskScore + "/100): additional verification by a claims officer");
        }
        if (stp) {
            reasons.add("all straight-through rules passed");
        }
        return new TriageResult(stp, investigate, triage.reserveMinor(), reasons);
    }
}

package com.insurai.platform.core.claimfraud.domain;

import java.util.Map;

/** One triggered rule: how much it added, why, and the evidence, so a reviewer can check it rather than trust it. */
public record FraudSignal(String ruleCode, int weight, String explanation, Map<String, String> evidence) {

    public FraudSignal {
        evidence = evidence == null ? Map.of() : Map.copyOf(evidence);
    }
}

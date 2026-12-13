package com.insurai.platform.core.claimfraud.domain;

/** Triage bands for a 0-100 risk score: LOW 0-29, MEDIUM 30-59, HIGH 60-100. A triage signal, never a verdict. */
public enum RiskLevel {
    LOW, MEDIUM, HIGH;

    public static RiskLevel of(int score) {
        if (score < 0 || score > 100) {
            throw new IllegalArgumentException("risk score must be 0..100: " + score);
        }
        return score >= 60 ? HIGH : score >= 30 ? MEDIUM : LOW;
    }
}

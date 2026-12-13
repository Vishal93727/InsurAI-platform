package com.insurai.platform.core.ai.domain;

import java.util.Locale;
import java.util.Optional;

public enum DocumentType {
    MEDICAL_BILL, DISCHARGE_SUMMARY, PRESCRIPTION, DIAGNOSTIC_REPORT, CLAIM_FORM, OTHER;

    /** Accepts the enum name or a natural synonym, in any case and with any separators. */
    public static Optional<DocumentType> parse(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String k = raw.strip().toUpperCase(Locale.ROOT).replaceAll("[^A-Z]+", "_").replaceAll("^_+|_+$", "");
        switch (k) {
            case "MEDICAL_BILL": case "BILL": case "INVOICE": case "HOSPITAL_BILL": case "MEDICAL_INVOICE":
                return Optional.of(MEDICAL_BILL);
            case "DISCHARGE_SUMMARY": case "DISCHARGE": case "DISCHARGE_REPORT":
                return Optional.of(DISCHARGE_SUMMARY);
            case "PRESCRIPTION": case "RX":
                return Optional.of(PRESCRIPTION);
            case "DIAGNOSTIC_REPORT": case "LAB_REPORT": case "DIAGNOSTIC": case "TEST_REPORT":
                return Optional.of(DIAGNOSTIC_REPORT);
            case "CLAIM_FORM":
                return Optional.of(CLAIM_FORM);
            case "OTHER": case "UNKNOWN":
                return Optional.of(OTHER);
            default:
                return Optional.empty();
        }
    }
}

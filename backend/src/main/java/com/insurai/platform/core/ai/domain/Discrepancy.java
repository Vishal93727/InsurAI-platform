package com.insurai.platform.core.ai.domain;

/** A possible mismatch for a person to look at. The checker raises it; a reviewer decides whether it is real. */
public record Discrepancy(Kind kind, Severity severity, String message, String expected, String actual) {

    public enum Kind {
        AMOUNT_MISMATCH, DATE_MISMATCH, HOSPITAL_MISMATCH, DUPLICATE_INVOICE, MISSING_FIELDS, NON_INR_CURRENCY,
        NO_MEDICAL_BILL, INSTRUCTION_LIKE_TEXT, UNREADABLE_DOCUMENT
    }

    public enum Severity { INFO, WARNING }
}

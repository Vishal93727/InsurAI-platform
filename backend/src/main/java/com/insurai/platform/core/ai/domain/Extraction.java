package com.insurai.platform.core.ai.domain;

import java.time.LocalDate;
import java.util.List;

/**
 * What was read from one document. Money is integer minor units (paise), like the rest of the platform. Every
 * extraction is a <em>proposal</em>: it carries warnings and is stored as needing a person's verification.
 */
public record Extraction(DocumentType type, String hospitalName, String invoiceNumber, LocalDate billDate,
                         Long totalAmountMinor, String currency, String patientName, List<String> warnings) {

    public Extraction {
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }

    public Extraction withWarning(String warning) {
        List<String> all = new java.util.ArrayList<>(warnings);
        all.add(warning);
        return new Extraction(type, hospitalName, invoiceNumber, billDate, totalAmountMinor, currency, patientName, all);
    }
}

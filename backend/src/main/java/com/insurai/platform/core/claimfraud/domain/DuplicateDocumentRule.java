package com.insurai.platform.core.claimfraud.domain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The same evidence submitted twice. Two independent tests: a byte-identical file (SHA-256) on another claim, and
 * the same invoice number from the same hospital on another claim, which catches a re-scanned or re-exported bill
 * that no longer matches byte for byte.
 */
public final class DuplicateDocumentRule implements FraudRule {

    public static final String CODE = "DUPLICATE_DOCUMENT";

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public String title() {
        return "Duplicate invoice or document";
    }

    @Override
    public String description() {
        return "A document or invoice on this claim was already submitted on another claim.";
    }

    @Override
    public Map<String, String> defaultParams() {
        return Map.of();
    }

    @Override
    public Optional<Hit> evaluate(ClaimFacts facts, RuleConfig config) {
        List<String> reasons = new ArrayList<>();
        Map<String, String> evidence = new LinkedHashMap<>();
        for (ClaimFacts.DocumentFact d : facts.documents()) {
            if (!d.sameFileIn().isEmpty()) {
                reasons.add("file '" + d.fileName() + "' is byte-identical to a document already submitted on claim "
                        + Text.refs(d.sameFileIn()));
                evidence.put("sha256:" + d.fileName(), d.sha256());
            }
        }
        for (ClaimFacts.InvoiceFact i : facts.invoices()) {
            if (!i.sameInvoiceIn().isEmpty()) {
                reasons.add("invoice " + i.invoiceNumber() + (i.hospital() == null ? "" : " from " + i.hospital())
                        + " was already submitted on claim " + Text.refs(i.sameInvoiceIn()));
                evidence.put("invoice:" + i.invoiceNumber(), Text.refs(i.sameInvoiceIn()));
            }
        }
        return reasons.isEmpty() ? Optional.empty() : Optional.of(new Hit(String.join("; ", reasons), evidence));
    }
}

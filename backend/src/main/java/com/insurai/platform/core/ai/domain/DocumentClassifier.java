package com.insurai.platform.core.ai.domain;

import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Cheap keyword classification: the fallback when no model is available, and a sanity check on the model's answer. */
public final class DocumentClassifier {

    private static final Map<DocumentType, List<String>> KEYWORDS = new EnumMap<>(DocumentType.class);

    static {
        KEYWORDS.put(DocumentType.MEDICAL_BILL, List.of("invoice", "bill no", "bill number", "grand total", "amount payable",
                "net payable", "total amount", "gst", "receipt", "billing"));
        KEYWORDS.put(DocumentType.DISCHARGE_SUMMARY, List.of("discharge summary", "date of discharge", "date of admission",
                "diagnosis at discharge", "condition at discharge", "discharge advice", "hospital course"));
        KEYWORDS.put(DocumentType.PRESCRIPTION, List.of("prescription", "rx", "dosage", " mg", "tab.", "cap.", "syrup",
                "twice daily", "after food"));
        KEYWORDS.put(DocumentType.DIAGNOSTIC_REPORT, List.of("reference range", "specimen", "pathology", "radiology",
                "test result", "laboratory", "lab report", "haemoglobin", "ultrasound", "x-ray"));
        KEYWORDS.put(DocumentType.CLAIM_FORM, List.of("claim form", "declaration", "policy number", "claimant"));
    }

    private DocumentClassifier() {
    }

    public static DocumentType classify(String text, DocumentType hint) {
        String t = text == null ? "" : text.toLowerCase(Locale.ROOT);
        DocumentType best = null;
        int bestScore = 0;
        for (Map.Entry<DocumentType, List<String>> e : KEYWORDS.entrySet()) {
            int score = 0;
            for (String k : e.getValue()) {
                if (t.contains(k)) {
                    score++;
                }
            }
            if (score > bestScore) {
                best = e.getKey();
                bestScore = score;
            }
        }
        if (best != null) {
            return best;
        }
        return hint == null ? DocumentType.OTHER : hint;
    }
}

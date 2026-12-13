package com.insurai.platform.core.ai.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The deterministic, factual summary. Always available, and the only source of facts a model may rephrase. */
public final class SummaryBuilder {

    private SummaryBuilder() {
    }

    public static String build(String claimNumber, long claimedMinor, List<DiscrepancyChecker.Read> reads,
                               List<Discrepancy> discrepancies) {
        StringBuilder b = new StringBuilder();
        b.append("Claim ").append(claimNumber).append(" requests ").append(money(claimedMinor)).append(". ");

        long readable = reads.stream().filter(r -> r.extraction() != null).count();
        b.append(reads.size()).append(" document(s) uploaded, ").append(readable).append(" read automatically");
        List<String> kinds = new ArrayList<>();
        for (DocumentType t : DocumentType.values()) {
            long n = reads.stream().filter(r -> r.extraction() != null && r.extraction().type() == t).count();
            if (n > 0) {
                kinds.add(n + " " + t.name().toLowerCase(Locale.ROOT).replace('_', ' '));
            }
        }
        b.append(kinds.isEmpty() ? ". " : " (" + String.join(", ", kinds) + "). ");

        for (DiscrepancyChecker.Read r : reads) {
            Extraction e = r.extraction();
            if (e == null || e.type() != DocumentType.MEDICAL_BILL) {
                continue;
            }
            b.append("Bill");
            if (e.invoiceNumber() != null) b.append(' ').append(e.invoiceNumber());
            if (e.hospitalName() != null) b.append(" from ").append(e.hospitalName());
            if (e.billDate() != null) b.append(" dated ").append(e.billDate());
            if (e.totalAmountMinor() != null) b.append(" for ").append(money(e.totalAmountMinor()));
            b.append(". ");
        }

        long warnings = discrepancies.stream().filter(d -> d.severity() == Discrepancy.Severity.WARNING).count();
        if (warnings == 0) {
            b.append("No discrepancies were noticed between the claim form and the documents. ");
        } else {
            b.append(warnings).append(" possible discrepanc").append(warnings == 1 ? "y" : "ies").append(": ");
            b.append(String.join("; ", discrepancies.stream().filter(d -> d.severity() == Discrepancy.Severity.WARNING)
                    .map(Discrepancy::message).toList())).append(". ");
        }
        b.append("All extracted values are unverified until a reviewer confirms them.");
        return b.toString();
    }

    static String money(long minor) {
        return String.format(Locale.ROOT, "INR %,.2f", minor / 100.0);
    }
}

package com.insurai.platform.core.ai.domain;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import com.insurai.platform.core.ai.domain.Discrepancy.Kind;
import com.insurai.platform.core.ai.domain.Discrepancy.Severity;

/**
 * Compares what the claimant said with what the documents say. Pure arithmetic and string comparison: the model
 * only supplied the extracted fields, and the comparison itself is deterministic and repeatable. Everything it
 * reports is a <em>possible</em> discrepancy, since the extraction may be the thing that is wrong.
 */
public final class DiscrepancyChecker {

    public record ClaimForm(long claimedMinor, LocalDate treatmentDate) {
    }

    /** An extraction together with the document it came from and anything the guard noted about its text. */
    public record Read(UUID documentId, String fileName, Extraction extraction, List<String> guardFindings) {
        public Read {
            guardFindings = guardFindings == null ? List.of() : List.copyOf(guardFindings);
        }
    }

    /** An invoice already on file for some other claim. */
    public record SeenInvoice(String invoiceNumber, String hospital, String claimNumber) {
    }

    private final double tolerance;
    private final int billWindowDays;

    public DiscrepancyChecker(double tolerancePct, int billWindowDays) {
        this.tolerance = tolerancePct / 100.0;
        this.billWindowDays = billWindowDays;
    }

    public List<Discrepancy> check(ClaimForm form, List<Read> reads, List<SeenInvoice> seen) {
        List<Discrepancy> out = new ArrayList<>();
        List<Read> bills = reads.stream().filter(r -> r.extraction() != null
                && r.extraction().type() == DocumentType.MEDICAL_BILL).toList();

        for (Read r : reads) {
            for (String finding : r.guardFindings()) {
                out.add(new Discrepancy(Kind.INSTRUCTION_LIKE_TEXT, Severity.WARNING,
                        "'" + r.fileName() + "' contains " + finding, null, null));
            }
            if (r.extraction() == null) {
                out.add(new Discrepancy(Kind.UNREADABLE_DOCUMENT, Severity.INFO,
                        "'" + r.fileName() + "' could not be read automatically (scanned image or unsupported file); "
                                + "review it by eye", null, null));
            }
        }

        if (bills.isEmpty()) {
            out.add(new Discrepancy(Kind.NO_MEDICAL_BILL, Severity.INFO,
                    "no medical bill could be read among the uploaded documents", null, null));
            return out;
        }

        for (Read r : bills) {
            Extraction e = r.extraction();
            List<String> missing = new ArrayList<>();
            if (e.invoiceNumber() == null) missing.add("invoice number");
            if (e.billDate() == null) missing.add("bill date");
            if (e.totalAmountMinor() == null) missing.add("total amount");
            if (e.hospitalName() == null) missing.add("hospital name");
            if (!missing.isEmpty()) {
                out.add(new Discrepancy(Kind.MISSING_FIELDS, Severity.INFO,
                        "'" + r.fileName() + "': could not read " + String.join(", ", missing)
                                + "; enter them when verifying", null, null));
            }
            if (e.currency() != null && !e.currency().equals("INR")) {
                out.add(new Discrepancy(Kind.NON_INR_CURRENCY, Severity.WARNING,
                        "'" + r.fileName() + "' is priced in " + e.currency(), "INR", e.currency()));
            }
            if (e.billDate() != null && form.treatmentDate() != null) {
                if (e.billDate().isBefore(form.treatmentDate().minusDays(1))) {
                    out.add(new Discrepancy(Kind.DATE_MISMATCH, Severity.WARNING,
                            "bill " + label(e) + " is dated " + e.billDate() + ", before the stated treatment date "
                                    + form.treatmentDate(), form.treatmentDate().toString(), e.billDate().toString()));
                } else if (e.billDate().isAfter(form.treatmentDate().plusDays(billWindowDays))) {
                    out.add(new Discrepancy(Kind.DATE_MISMATCH, Severity.WARNING,
                            "bill " + label(e) + " is dated " + e.billDate() + ", more than " + billWindowDays
                                    + " days after the stated treatment date " + form.treatmentDate(),
                            form.treatmentDate().toString(), e.billDate().toString()));
                }
            }
            for (SeenInvoice s : seen) {
                if (e.invoiceNumber() != null && s.invoiceNumber() != null
                        && Parsing.squash(e.invoiceNumber()).equals(Parsing.squash(s.invoiceNumber()))
                        && sameHospital(e.hospitalName(), s.hospital())) {
                    out.add(new Discrepancy(Kind.DUPLICATE_INVOICE, Severity.WARNING,
                            "invoice " + e.invoiceNumber() + " was already submitted on claim " + s.claimNumber(),
                            null, s.claimNumber()));
                }
            }
        }

        List<Long> amounts = bills.stream().map(r -> r.extraction().totalAmountMinor()).filter(a -> a != null).toList();
        if (!amounts.isEmpty()) {
            long total = amounts.stream().mapToLong(Long::longValue).sum();
            if (form.claimedMinor() > total * (1 + tolerance)) {
                out.add(new Discrepancy(Kind.AMOUNT_MISMATCH, Severity.WARNING,
                        String.format(Locale.ROOT, "the claim form asks for INR %,.2f but the bills read total INR %,.2f",
                                form.claimedMinor() / 100.0, total / 100.0),
                        String.valueOf(form.claimedMinor()), String.valueOf(total)));
            }
        }

        List<String> hospitals = bills.stream().map(r -> r.extraction().hospitalName()).filter(h -> h != null)
                .map(Parsing::squash).distinct().toList();
        reads.stream().filter(r -> r.extraction() != null && r.extraction().type() == DocumentType.DISCHARGE_SUMMARY
                && r.extraction().hospitalName() != null).forEach(r -> {
            String h = Parsing.squash(r.extraction().hospitalName());
            if (!hospitals.isEmpty() && hospitals.stream().noneMatch(b -> b.contains(h) || h.contains(b))) {
                out.add(new Discrepancy(Kind.HOSPITAL_MISMATCH, Severity.WARNING,
                        "the discharge summary names '" + r.extraction().hospitalName()
                                + "' but the bill is from a different hospital", null, r.extraction().hospitalName()));
            }
        });
        return out;
    }

    private static boolean sameHospital(String a, String b) {
        if (a == null || b == null) {
            return true; // an invoice number alone is still worth a look
        }
        String x = Parsing.squash(a);
        String y = Parsing.squash(b);
        return x.contains(y) || y.contains(x);
    }

    private static String label(Extraction e) {
        return e.invoiceNumber() == null ? "" : e.invoiceNumber();
    }
}

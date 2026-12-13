package com.insurai.platform.core.claimfraud.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Everything the rules may look at, gathered up front so a rule is a pure function of its input. Rules never
 * query anything; that is what keeps them unit-testable and their results reproducible.
 */
public record ClaimFacts(
        UUID claimId,
        String claimNumber,
        String holder,
        long claimedMinor,
        long coverageLimitMinor,
        Instant lossAt,
        Instant reportedAt,
        Instant policyStart,
        List<DocumentFact> documents,
        List<InvoiceFact> invoices,
        List<PriorClaim> priorClaims,
        List<Instant> holderSubmissions) {

    public ClaimFacts {
        documents = documents == null ? List.of() : List.copyOf(documents);
        invoices = invoices == null ? List.of() : List.copyOf(invoices);
        priorClaims = priorClaims == null ? List.of() : List.copyOf(priorClaims);
        holderSubmissions = holderSubmissions == null ? List.of() : List.copyOf(holderSubmissions);
    }

    /** A claim somewhere else in the system, named so an explanation can point at it. */
    public record ClaimRef(UUID claimId, String number) {
    }

    /** An uploaded file and where else a byte-identical copy (same SHA-256) was submitted. */
    public record DocumentFact(UUID documentId, String fileName, String sha256, List<ClaimRef> sameFileIn) {
        public DocumentFact {
            sameFileIn = sameFileIn == null ? List.of() : List.copyOf(sameFileIn);
        }
    }

    /**
     * What was read off a medical bill, and whether a person has confirmed it. {@code sameInvoiceIn} lists other
     * claims that carried the same invoice number from the same hospital.
     */
    public record InvoiceFact(UUID documentId, String invoiceNumber, String hospital, Long amountMinor,
                              LocalDate billDate, boolean verified, List<ClaimRef> sameInvoiceIn) {
        public InvoiceFact {
            sameInvoiceIn = sameInvoiceIn == null ? List.of() : List.copyOf(sameInvoiceIn);
        }
    }

    public record PriorClaim(UUID claimId, String number, long claimedMinor, Instant reportedAt, String status) {
    }
}

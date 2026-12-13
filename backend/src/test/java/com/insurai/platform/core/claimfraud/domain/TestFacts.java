package com.insurai.platform.core.claimfraud.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Builder for claim facts with sensible, unremarkable defaults: nothing fires unless a test makes it. */
final class TestFacts {

    static final UUID CLAIM = UUID.fromString("00000000-0000-0000-0000-000000000001");
    static final Instant NOW = Instant.parse("2026-10-20T10:00:00Z");

    long claimed = 4_500_000;            // INR 45,000
    long limit = 100_000_000;            // INR 10,00,000
    Instant lossAt = Instant.parse("2026-10-12T08:00:00Z");
    Instant reportedAt = NOW;
    Instant policyStart = Instant.parse("2026-01-01T00:00:00Z");
    List<ClaimFacts.DocumentFact> documents = new ArrayList<>();
    List<ClaimFacts.InvoiceFact> invoices = new ArrayList<>();
    List<ClaimFacts.PriorClaim> prior = new ArrayList<>();
    List<Instant> submissions = new ArrayList<>();

    static TestFacts facts() {
        return new TestFacts();
    }

    TestFacts claimed(long v) {
        this.claimed = v;
        return this;
    }

    TestFacts prior(String number, long amount, String reported) {
        prior.add(new ClaimFacts.PriorClaim(UUID.randomUUID(), number, amount, Instant.parse(reported), "REJECTED"));
        return this;
    }

    TestFacts duplicateFile(String name, String claimNumber) {
        documents.add(new ClaimFacts.DocumentFact(UUID.randomUUID(), name, "a".repeat(64),
                List.of(new ClaimFacts.ClaimRef(UUID.randomUUID(), claimNumber))));
        return this;
    }

    TestFacts invoice(String no, Long amount, String billDate, boolean verified) {
        invoices.add(new ClaimFacts.InvoiceFact(UUID.randomUUID(), no, "ABC Hospital", amount,
                billDate == null ? null : LocalDate.parse(billDate), verified, List.of()));
        return this;
    }

    TestFacts duplicateInvoice(String no, String claimNumber) {
        invoices.add(new ClaimFacts.InvoiceFact(UUID.randomUUID(), no, "ABC Hospital", claimed,
                LocalDate.parse("2026-10-12"), true, List.of(new ClaimFacts.ClaimRef(UUID.randomUUID(), claimNumber))));
        return this;
    }

    TestFacts submitted(String at) {
        submissions.add(Instant.parse(at));
        return this;
    }

    ClaimFacts build() {
        return new ClaimFacts(CLAIM, "CLM-2026-000099", "holder@example.test", claimed, limit, lossAt, reportedAt,
                policyStart, documents, invoices, prior, submissions);
    }
}

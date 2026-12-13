package com.insurai.platform.core.claimfraud.domain;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Evidence that disagrees with the claim form: the claim asks for more than the invoices total, or a bill is dated
 * before the treatment or long after it. The bill fields come from document extraction, which can be wrong, so by
 * default only values a person has verified count (requireVerified=true). That is the line between "the AI
 * noticed something" and "a rule fired". Parameters: tolerancePct (5), billWindowDays (45), requireVerified.
 */
public final class InvoiceInconsistencyRule implements FraudRule {

    public static final String CODE = "INVOICE_INCONSISTENCY";

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public String title() {
        return "Invoice inconsistent with the claim";
    }

    @Override
    public String description() {
        return "Verified invoice data contradicts the claim form (amount or dates).";
    }

    @Override
    public Map<String, String> defaultParams() {
        return Map.of("tolerancePct", "5", "billWindowDays", "45", "requireVerified", "true");
    }

    @Override
    public Optional<Hit> evaluate(ClaimFacts facts, RuleConfig config) {
        double tolerance = config.doubleParam("tolerancePct", 5) / 100.0;
        int window = config.intParam("billWindowDays", 45);
        boolean requireVerified = config.boolParam("requireVerified", true);
        List<ClaimFacts.InvoiceFact> usable = facts.invoices().stream()
                .filter(i -> !requireVerified || i.verified()).toList();
        if (usable.isEmpty()) {
            return Optional.empty();
        }
        List<String> reasons = new ArrayList<>();
        Map<String, String> evidence = new LinkedHashMap<>();

        List<ClaimFacts.InvoiceFact> priced = usable.stream().filter(i -> i.amountMinor() != null).toList();
        if (!priced.isEmpty()) {
            long total = priced.stream().mapToLong(ClaimFacts.InvoiceFact::amountMinor).sum();
            // A claim for less than the bills is normal (a partial claim); more than the bills is not.
            if (facts.claimedMinor() > total * (1 + tolerance)) {
                reasons.add(String.format(Locale.ROOT, "the claim asks for %s but the verified invoices total %s "
                        + "(tolerance %.0f%%)", Text.money(facts.claimedMinor()), Text.money(total), tolerance * 100));
                evidence.put("claimedMinor", String.valueOf(facts.claimedMinor()));
                evidence.put("invoiceTotalMinor", String.valueOf(total));
            }
        }
        // Dates are compared in UTC with a one-day grace, so a bill and an admission either side of midnight agree.
        LocalDate treatment = facts.lossAt().atZone(ZoneOffset.UTC).toLocalDate();
        for (ClaimFacts.InvoiceFact i : usable) {
            if (i.billDate() == null) {
                continue;
            }
            if (i.billDate().isBefore(treatment.minusDays(1))) {
                reasons.add("invoice " + i.invoiceNumber() + " is dated " + i.billDate()
                        + ", before the stated treatment date " + treatment);
                evidence.put("billDate:" + i.invoiceNumber(), i.billDate().toString());
            } else if (i.billDate().isAfter(treatment.plusDays(window))) {
                reasons.add("invoice " + i.invoiceNumber() + " is dated " + i.billDate() + ", more than " + window
                        + " days after the stated treatment date " + treatment);
                evidence.put("billDate:" + i.invoiceNumber(), i.billDate().toString());
            }
        }
        return reasons.isEmpty() ? Optional.empty() : Optional.of(new Hit(String.join("; ", reasons), evidence));
    }
}

package com.insurai.platform.core.ai.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Turns a model's JSON into an {@link Extraction}, or into a list of specific, actionable errors. The errors are
 * written to be pasted back to the model in a repair prompt, so each says which field is wrong and what is
 * expected. Nothing the model emits is trusted until it passes here.
 */
public final class ExtractionParser {

    private static final Set<String> KNOWN = Set.of("documentType", "hospitalName", "invoiceNumber", "billDate",
            "totalAmount", "currency", "patientName");
    private static final Pattern INVOICE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9/_.\\-]{2,39}");
    private static final LocalDate EARLIEST = LocalDate.of(2000, 1, 1);
    private static final long MAX_MINOR = 100_000_000_000L; // INR 1,000,000,000

    public record Result(Extraction extraction, List<String> errors) {
        public boolean ok() {
            return errors.isEmpty();
        }
    }

    private ExtractionParser() {
    }

    public static Result parse(Map<String, Object> json, LocalDate today) {
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        int ignored = 0;
        for (String key : json.keySet()) {
            if (!KNOWN.contains(key) && ignored++ < 3) {
                warnings.add("ignored unexpected field '" + trim(key, 30) + "' in the model output");
            }
        }

        DocumentType type = null;
        Object rawType = json.get("documentType");
        if (rawType == null) {
            errors.add("documentType is required; one of " + java.util.Arrays.toString(DocumentType.values()));
        } else {
            Optional<DocumentType> parsed = DocumentType.parse(String.valueOf(rawType));
            if (parsed.isEmpty()) {
                errors.add("documentType '" + trim(String.valueOf(rawType), 40) + "' is not valid; use one of "
                        + java.util.Arrays.toString(DocumentType.values()));
            } else {
                type = parsed.get();
            }
        }

        String hospital = text(json.get("hospitalName"), "hospitalName", 120, 2, errors);
        String patient = text(json.get("patientName"), "patientName", 120, 2, errors);
        String invoice = text(json.get("invoiceNumber"), "invoiceNumber", 40, 3, errors);
        if (invoice != null && !INVOICE.matcher(invoice).matches()) {
            errors.add("invoiceNumber '" + trim(invoice, 40) + "' must be 3-40 letters, digits or / _ . - characters");
            invoice = null;
        }

        LocalDate billDate = null;
        String rawDate = text(json.get("billDate"), "billDate", 40, 6, errors);
        if (rawDate != null) {
            Optional<LocalDate> d = Parsing.date(rawDate);
            if (d.isEmpty()) {
                errors.add("billDate '" + rawDate + "' is not a recognisable date; use yyyy-MM-dd");
            } else if (d.get().isAfter(today.plusDays(1))) {
                errors.add("billDate " + d.get() + " is in the future");
            } else if (d.get().isBefore(EARLIEST)) {
                errors.add("billDate " + d.get() + " is implausibly old");
            } else {
                billDate = d.get();
            }
        }

        Long total = null;
        Object rawTotal = json.get("totalAmount");
        if (rawTotal != null && !(rawTotal instanceof String && ((String) rawTotal).isBlank())) {
            Optional<Long> minor = Optional.empty();
            if (rawTotal instanceof BigDecimal) {
                BigDecimal n = (BigDecimal) rawTotal;
                if (n.scale() <= 2 && n.signum() > 0 && n.compareTo(new BigDecimal("1000000000")) <= 0) {
                    minor = Optional.of(n.movePointRight(2).longValueExact());
                }
            } else if (rawTotal instanceof String) {
                minor = Parsing.amountMinor((String) rawTotal);
            }
            if (minor.isEmpty() || minor.get() <= 0 || minor.get() > MAX_MINOR) {
                errors.add("totalAmount '" + trim(String.valueOf(rawTotal), 40)
                        + "' must be a positive amount in rupees with at most two decimals");
            } else {
                total = minor.get();
            }
        }

        String currency = text(json.get("currency"), "currency", 3, 3, errors);
        currency = currency == null ? "INR" : currency.toUpperCase(Locale.ROOT);
        if (!currency.equals("INR")) {
            warnings.add("currency is " + currency + "; amounts are compared as rupees, so check this one");
        }

        if (type == DocumentType.MEDICAL_BILL) {
            if (invoice == null) {
                errors.add("a MEDICAL_BILL needs an invoiceNumber");
            }
            if (billDate == null && rawDate == null) {
                errors.add("a MEDICAL_BILL needs a billDate");
            }
            if (total == null && rawTotal == null) {
                errors.add("a MEDICAL_BILL needs a totalAmount");
            }
        }

        if (!errors.isEmpty()) {
            return new Result(null, errors);
        }
        return new Result(new Extraction(type, hospital, invoice, billDate, total, currency, patient, warnings), errors);
    }

    /** Null for missing, blank or placeholder values; an error for the wrong shape or length. */
    private static String text(Object v, String field, int max, int min, List<String> errors) {
        if (v == null) {
            return null;
        }
        if (!(v instanceof String) && !(v instanceof BigDecimal)) {
            errors.add(field + " must be text");
            return null;
        }
        String s = String.valueOf(v).replaceAll("\\p{Cntrl}", " ").strip();
        String lower = s.toLowerCase(Locale.ROOT);
        if (s.isEmpty() || lower.equals("null") || lower.equals("n/a") || lower.equals("na") || lower.equals("unknown")
                || lower.equals("none") || lower.equals("not found") || lower.equals("not available")) {
            return null;
        }
        if (s.length() > max) {
            errors.add(field + " is longer than " + max + " characters");
            return null;
        }
        if (s.length() < min) {
            errors.add(field + " is shorter than " + min + " characters");
            return null;
        }
        if (!PromptGuard.scan(s).isEmpty()) {
            errors.add(field + " contains instruction-like text, not a " + field);
            return null;
        }
        return s;
    }

    private static String trim(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n) + "...";
    }
}

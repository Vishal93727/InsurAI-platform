package com.insurai.platform.core.ai.domain;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rule-based reading of a bill, used when no model is available or the model's output could not be validated.
 * Deliberately conservative: it returns only what it can find by pattern, leaves the rest empty, and always says
 * so. Doubles as the baseline the model is measured against in the evaluation.
 */
public final class HeuristicExtractor {

    private static final String DATE = "(\\d{4}-\\d{2}-\\d{2}|\\d{1,2}[-/.]\\d{1,2}[-/.]\\d{4}|\\d{1,2}(?:st|nd|rd|th)?\\s+[A-Za-z]{3,9}\\.?,?\\s+\\d{4})";
    private static final Pattern INVOICE = Pattern.compile(
            "(?i)(?:invoice|bill|receipt)\\s*(?:no\\.?|number|num|#)\\s*[:\\-]?\\s*([A-Za-z0-9][A-Za-z0-9/_.\\-]{2,39})");
    private static final Pattern BILL_DATE = Pattern.compile(
            "(?i)(?:(?:bill|invoice|receipt)\\s*date|date\\s+of\\s+(?:bill|invoice|receipt))\\s*[:\\-]?\\s*" + DATE);
    private static final Pattern ANY_DATE = Pattern.compile("(?i)(?<!admission )(?<!discharge )(?<!birth )\\bdate\\s*[:\\-]\\s*" + DATE);
    private static final Pattern HOSPITAL = Pattern.compile(
            "(?i)\\b(?:hospital|clinic|medical\\s+cent(?:re|er)|nursing\\s+home|healthcare|health\\s+care)\\b");
    private static final Pattern PATIENT = Pattern.compile("(?i)patient(?:\\s+name)?\\s*[:\\-]\\s*([^\\n\\r]{2,80})");
    private static final String AMOUNT = "\\s*(?:\\([^)]*\\))?\\s*[:\\-\u2013]?\\s*(?:\u20B9|rs\\.?|inr)?\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)";
    /** Most specific label first: a "Grand Total" beats a subtotal that also says "Total". */
    private static final List<Pattern> TOTALS = List.of(
            Pattern.compile("(?i)grand\\s+total" + AMOUNT),
            Pattern.compile("(?i)(?:net\\s+(?:amount\\s+)?payable|amount\\s+payable|balance\\s+due|amount\\s+due)" + AMOUNT),
            Pattern.compile("(?i)(?:total\\s+(?:bill\\s+)?amount|bill\\s+amount|invoice\\s+(?:total|amount))" + AMOUNT),
            // A bare "total" must not be a subtotal: reporting a subtotal as the amount is worse than reporting nothing.
            Pattern.compile("(?i)(?<!sub )(?<!sub-)(?<!sub)\\btotal" + AMOUNT));

    private HeuristicExtractor() {
    }

    public static Extraction extract(String text, DocumentType hint, LocalDate today) {
        String t = text == null ? "" : text;
        List<String> warnings = new ArrayList<>();
        warnings.add("read by pattern matching, not by a model: please verify every value");

        DocumentType type = DocumentClassifier.classify(t, hint);

        String invoice = null;
        Matcher m = INVOICE.matcher(t);
        if (m.find()) {
            invoice = m.group(1).replaceAll("[.,;:]+$", "");
        }

        LocalDate date = null;
        Matcher dm = BILL_DATE.matcher(t);
        if (dm.find()) {
            date = Parsing.date(dm.group(1)).orElse(null);
        }
        if (date == null) {
            Matcher any = ANY_DATE.matcher(t);
            if (any.find()) {
                date = Parsing.date(any.group(1)).orElse(null);
            }
        }
        if (date != null && (date.isAfter(today.plusDays(1)) || date.isBefore(LocalDate.of(2000, 1, 1)))) {
            warnings.add("a date was found but is implausible: " + date);
            date = null;
        }

        Long total = null;
        for (Pattern p : TOTALS) {
            long best = -1;
            Matcher tm = p.matcher(t);
            while (tm.find()) {
                Optional<Long> v = Parsing.amountMinor(tm.group(1));
                if (v.isPresent() && v.get() > best) {
                    best = v.get();
                }
            }
            if (best > 0) {
                total = best;
                break;
            }
        }

        String hospital = null;
        for (String line : t.split("\\R")) {
            String l = line.strip();
            if (l.length() >= 3 && l.length() <= 120 && HOSPITAL.matcher(l).find()) {
                // "Dr. Mehta, City Clinic" names the clinic, not the doctor: keep the segment that says so.
                String name = l;
                for (String segment : l.split("[,|]|\\s[-\u2013\u2014]\\s")) {
                    if (HOSPITAL.matcher(segment).find()) {
                        name = segment;
                        break;
                    }
                }
                hospital = name.replaceAll("(?i)^\\s*(?:hospital|name of hospital)\\s*[:\\-]\\s*", "").strip();
                break;
            }
        }

        String patient = null;
        Matcher pm = PATIENT.matcher(t);
        if (pm.find()) {
            patient = pm.group(1).strip().replaceAll("\\s{2,}.*$", "");
        }

        if (type == DocumentType.MEDICAL_BILL) {
            if (invoice == null) {
                warnings.add("no invoice number found");
            }
            if (total == null) {
                warnings.add("no total amount found");
            }
            if (date == null) {
                warnings.add("no bill date found");
            }
        }
        return new Extraction(type, hospital, invoice, date, total, "INR", patient, warnings);
    }
}

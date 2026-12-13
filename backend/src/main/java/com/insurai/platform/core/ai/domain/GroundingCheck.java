package com.insurai.platform.core.ai.domain;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hallucination check: a value a model "extracted" must actually be in the document. An invoice number, amount,
 * date or hospital that cannot be found in the text was invented, however plausible it looks, and is sent back
 * for repair or rejected. This is what makes a language model acceptable as a reader of evidence.
 */
public final class GroundingCheck {

    private static final Pattern NUMBER = Pattern.compile("[0-9][0-9,]*(?:\\.[0-9]{1,2})?");
    private static final Pattern DATE_TOKEN = Pattern.compile(
            "\\d{4}-\\d{2}-\\d{2}|\\d{1,2}[-/.]\\d{1,2}[-/.]\\d{4}|\\d{1,2}(?:st|nd|rd|th)?\\s+[A-Za-z]{3,9}\\.?,?\\s+\\d{4}"
                    + "|[A-Za-z]{3,9}\\.?\\s+\\d{1,2},?\\s+\\d{4}");

    private GroundingCheck() {
    }

    /** Problems found; empty means every extracted value is present in the text. */
    public static List<String> verify(String text, Extraction e) {
        List<String> problems = new ArrayList<>();
        String squashed = Parsing.squash(text);

        if (e.invoiceNumber() != null && !squashed.contains(Parsing.squash(e.invoiceNumber()))) {
            problems.add("invoiceNumber '" + e.invoiceNumber() + "' does not appear in the document");
        }
        if (e.totalAmountMinor() != null) {
            Set<Long> amounts = new HashSet<>();
            Matcher m = NUMBER.matcher(text);
            while (m.find()) {
                Parsing.amountMinor(m.group()).ifPresent(amounts::add);
            }
            if (!amounts.contains(e.totalAmountMinor())) {
                problems.add("totalAmount " + e.totalAmountMinor() / 100 + " does not appear in the document");
            }
        }
        if (e.billDate() != null) {
            Set<LocalDate> dates = new HashSet<>();
            Matcher m = DATE_TOKEN.matcher(text);
            while (m.find()) {
                Parsing.date(m.group()).ifPresent(dates::add);
            }
            if (!dates.contains(e.billDate())) {
                problems.add("billDate " + e.billDate() + " does not appear in the document");
            }
        }
        if (e.hospitalName() != null && !mostWordsPresent(text, e.hospitalName())) {
            problems.add("hospitalName '" + e.hospitalName() + "' does not appear in the document");
        }
        if (e.patientName() != null && !mostWordsPresent(text, e.patientName())) {
            problems.add("patientName '" + e.patientName() + "' does not appear in the document");
        }
        return problems;
    }

    private static boolean mostWordsPresent(String text, String phrase) {
        String hay = text.toLowerCase(Locale.ROOT);
        int total = 0;
        int found = 0;
        for (String w : phrase.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (w.length() < 3) {
                continue;
            }
            total++;
            if (hay.contains(w)) {
                found++;
            }
        }
        return total == 0 || found * 10 >= total * 6;
    }
}

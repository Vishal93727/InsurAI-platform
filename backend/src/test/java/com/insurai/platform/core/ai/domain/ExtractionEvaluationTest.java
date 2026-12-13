package com.insurai.platform.core.ai.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Measures the rule-based reader on the synthetic golden set (scripts/ai/generate_golden.py), field by field.
 *
 * <p>This is both the regression guard for the fallback path and the baseline any language model has to beat: the
 * same set can be pointed at a live model. About a tenth of the bills are deliberately hard (amounts only in
 * words, awkward labels, OCR-style noise) so the numbers are honest about what pattern matching cannot do. The
 * floors below sit just under the measured values; raise them when the reader improves, never to hide a loss.
 */
class ExtractionEvaluationTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 22);

    record Score(int right, int total) {
        double pct() {
            return total == 0 ? 0 : 100.0 * right / total;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> golden() throws Exception {
        List<Map<String, Object>> cases = new ArrayList<>();
        try (InputStream in = ExtractionEvaluationTest.class.getResourceAsStream("/ai-golden/cases.jsonl");
             BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (!line.isBlank()) {
                    cases.add(MiniJson.parseObject(line));
                }
            }
        }
        return cases;
    }

    private static boolean same(String a, String b) {
        return a != null && b != null && Parsing.squash(a).equals(Parsing.squash(b));
    }

    @Test
    @DisplayName("field-level accuracy of the rule-based reader on the golden set")
    @SuppressWarnings("unchecked")
    void measure() throws Exception {
        Map<String, int[]> scores = new LinkedHashMap<>();
        for (String f : new String[] {"documentType", "hospitalName", "patientName", "invoiceNumber", "billDate", "totalAmount"}) {
            scores.put(f, new int[2]);
        }
        int[] totalPrecision = new int[2]; // [correct, returned]
        Map<String, int[]> bySplit = new LinkedHashMap<>();
        bySplit.put("easy bills", new int[2]);
        bySplit.put("hard bills", new int[2]);

        List<Map<String, Object>> cases = golden();
        assertEquals(120, cases.size());
        for (Map<String, Object> c : cases) {
            Map<String, Object> exp = (Map<String, Object>) c.get("expected");
            boolean hard = Boolean.TRUE.equals(c.get("hard"));
            Extraction got = HeuristicExtractor.extract((String) c.get("text"), null, TODAY);
            boolean bill = "MEDICAL_BILL".equals(exp.get("documentType"));

            tally(scores, "documentType", got.type().name().equals(exp.get("documentType")));
            tally(scores, "hospitalName", same(got.hospitalName(), (String) exp.get("hospitalName")));
            tally(scores, "patientName", same(got.patientName(), (String) exp.get("patientName")));
            if (bill) {
                boolean inv = same(got.invoiceNumber(), (String) exp.get("invoiceNumber"));
                boolean date = got.billDate() != null && got.billDate().toString().equals(exp.get("billDate"));
                long expected = ((java.math.BigDecimal) exp.get("totalAmountMinor")).longValueExact();
                boolean total = got.totalAmountMinor() != null && got.totalAmountMinor() == expected;
                tally(scores, "invoiceNumber", inv);
                tally(scores, "billDate", date);
                tally(scores, "totalAmount", total);
                if (got.totalAmountMinor() != null) {
                    totalPrecision[1]++;
                    if (total) {
                        totalPrecision[0]++;
                    }
                }
                int[] split = bySplit.get(hard ? "hard bills" : "easy bills");
                split[1]++;
                if (inv && date && total) {
                    split[0]++;
                }
            }
        }

        StringBuilder report = new StringBuilder("\n  rule-based extraction, golden set (120 documents)\n");
        for (Map.Entry<String, int[]> e : scores.entrySet()) {
            report.append(String.format("    %-14s %5.1f%%  (%d/%d)%n", e.getKey(),
                    new Score(e.getValue()[0], e.getValue()[1]).pct(), e.getValue()[0], e.getValue()[1]));
        }
        report.append(String.format("    totalAmount precision (right when it answers) %5.1f%%  (%d/%d)%n",
                new Score(totalPrecision[0], totalPrecision[1]).pct(), totalPrecision[0], totalPrecision[1]));
        for (Map.Entry<String, int[]> e : bySplit.entrySet()) {
            report.append(String.format("    all three bill fields right, %-10s %5.1f%%  (%d/%d)%n", e.getKey(),
                    new Score(e.getValue()[0], e.getValue()[1]).pct(), e.getValue()[0], e.getValue()[1]));
        }
        System.out.println(report);

        assertTrue(pct(scores, "documentType") >= 98, "document type");
        assertTrue(pct(scores, "hospitalName") >= 98, "hospital");
        assertTrue(pct(scores, "patientName") >= 98, "patient");
        assertTrue(pct(scores, "invoiceNumber") >= 95, "invoice number");
        assertTrue(pct(scores, "billDate") >= 95, "bill date");
        assertTrue(pct(scores, "totalAmount") >= 88, "total amount recall");
        // Precision matters more than recall here: a wrong amount offered as fact is worse than none.
        assertTrue(100.0 * totalPrecision[0] / totalPrecision[1] >= 98, "total amount precision");
        int[] easy = bySplit.get("easy bills");
        assertTrue(100.0 * easy[0] / easy[1] >= 95, "easy bills, all three fields");
    }

    private static void tally(Map<String, int[]> m, String field, boolean ok) {
        int[] s = m.get(field);
        s[1]++;
        if (ok) {
            s[0]++;
        }
    }

    private static double pct(Map<String, int[]> m, String field) {
        int[] s = m.get(field);
        return 100.0 * s[0] / s[1];
    }
}

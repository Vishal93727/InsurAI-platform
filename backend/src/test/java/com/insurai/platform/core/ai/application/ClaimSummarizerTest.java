package com.insurai.platform.core.ai.application;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.insurai.platform.core.ai.domain.DiscrepancyChecker;
import com.insurai.platform.core.ai.domain.DocumentType;
import com.insurai.platform.core.ai.domain.Extraction;

class ClaimSummarizerTest {

    private static final List<DiscrepancyChecker.Read> READS = List.of(new DiscrepancyChecker.Read(UUID.randomUUID(),
            "bill.pdf", new Extraction(DocumentType.MEDICAL_BILL, "ABC Hospital", "INV-2026-001",
            LocalDate.of(2026, 10, 12), 4_500_000L, "INR", null, List.of()), List.of()));
    private static final String CLAIM = "CLM-2026-000001";

    private static ClaimSummarizer.Summary run(LlmClient llm) {
        return new ClaimSummarizer(llm).summarize(CLAIM, 4_500_000L, READS, List.of());
    }

    @Test
    @DisplayName("without a model, the deterministic summary is returned")
    void noModel() {
        var s = run(null);
        assertFalse(s.polishedByModel());
        assertTrue(s.text().contains(CLAIM));
    }

    @Test
    @DisplayName("a faithful rephrasing is kept")
    void faithfulRephrasing() {
        var s = run(new FakeLlm().reply("Claim CLM-2026-000001 asks for INR 45,000.00. One bill, INV-2026-001 from ABC "
                + "Hospital dated 2026-10-12, totals INR 45,000.00. Nothing is verified yet."));
        assertTrue(s.polishedByModel(), String.valueOf(s.notes()));
    }

    @Test
    @DisplayName("a reply that gives a verdict is discarded")
    void verdictDiscarded() {
        var s = run(new FakeLlm().reply("Claim CLM-2026-000001 for INR 45,000.00 should be approved."));
        assertFalse(s.polishedByModel());
        assertTrue(s.notes().get(0).contains("verdict"));
    }

    @Test
    @DisplayName("a reply that invents a figure is discarded")
    void inventedFigureDiscarded() {
        var s = run(new FakeLlm().reply("Claim CLM-2026-000001 asks for INR 45,000.00, with a prior claim of INR 12,500.00."));
        assertFalse(s.polishedByModel());
        assertTrue(s.notes().get(0).contains("1250000") || s.notes().get(0).contains("12500"));
    }

    @Test
    @DisplayName("a reply that does not identify the claim, is empty, or is too long is discarded")
    void malformedReplies() {
        assertFalse(run(new FakeLlm().reply("A claim for INR 45,000.00 was made.")).polishedByModel());
        assertFalse(run(new FakeLlm().reply("   ")).polishedByModel());
        assertFalse(run(new FakeLlm().reply("CLM-2026-000001 " + "word ".repeat(400))).polishedByModel());
    }

    @Test
    @DisplayName("an unavailable model gives the deterministic summary")
    void unavailable() {
        var s = run(new FakeLlm().fail("timeout"));
        assertFalse(s.polishedByModel());
        assertTrue(s.text().contains(CLAIM));
    }
}

package com.insurai.platform.core.ai.application;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.insurai.platform.core.ai.domain.Discrepancy;
import com.insurai.platform.core.ai.domain.DiscrepancyChecker;
import com.insurai.platform.core.ai.domain.NoDecisionLanguage;
import com.insurai.platform.core.ai.domain.SummaryBuilder;

/**
 * A reviewer-facing summary. The facts are always built deterministically; a model may only rephrase them. Its
 * rewrite is kept only if it passes three checks: it introduces no number that is not in the facts, it contains no
 * verdict ("should be rejected", "appears fraudulent"), and it names the claim. Otherwise the factual text is used.
 */
public final class ClaimSummarizer {

    private static final Pattern NUMBER = Pattern.compile("\\d[\\d,]*(?:\\.\\d+)?");

    public record Summary(String text, boolean polishedByModel, List<String> notes) {
    }

    private final LlmClient llm;

    public ClaimSummarizer(LlmClient llm) {
        this.llm = llm;
    }

    public Summary summarize(String claimNumber, long claimedMinor, List<DiscrepancyChecker.Read> reads,
                             List<Discrepancy> discrepancies) {
        String facts = SummaryBuilder.build(claimNumber, claimedMinor, reads, discrepancies);
        if (llm == null) {
            return new Summary(facts, false, List.of("factual summary (no language model configured)"));
        }
        String reply;
        try {
            reply = llm.complete(Prompts.SUMMARY_SYSTEM, Prompts.summaryUser(facts));
        } catch (LlmUnavailableException e) {
            return new Summary(facts, false, List.of("factual summary (language model unavailable)"));
        }
        String text = reply == null ? "" : reply.strip();
        if (text.isEmpty() || text.length() > 1500) {
            return new Summary(facts, false, List.of("factual summary (model reply empty or too long)"));
        }
        if (NoDecisionLanguage.violates(text)) {
            return new Summary(facts, false, List.of("factual summary (model reply contained a verdict, discarded)"));
        }
        if (!text.contains(claimNumber)) {
            return new Summary(facts, false, List.of("factual summary (model reply did not identify the claim)"));
        }
        Set<String> allowed = numbers(facts);
        for (String n : numbers(text)) {
            if (!allowed.contains(n)) {
                return new Summary(facts, false, List.of("factual summary (model reply contained a figure not in the "
                        + "facts: " + n + ")"));
            }
        }
        return new Summary(text, true, List.of("rephrased by the language model; figures checked against the facts"));
    }

    private static Set<String> numbers(String s) {
        Set<String> out = new HashSet<>();
        Matcher m = NUMBER.matcher(s);
        while (m.find()) {
            String n = m.group().replace(",", "").replaceAll("\\.$", "");
            if (n.length() >= 3) {
                out.add(n);
            }
        }
        return out;
    }
}

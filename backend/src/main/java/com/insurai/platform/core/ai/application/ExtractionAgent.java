package com.insurai.platform.core.ai.application;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import com.insurai.platform.core.ai.domain.DocumentClassifier;
import com.insurai.platform.core.ai.domain.DocumentType;
import com.insurai.platform.core.ai.domain.Extraction;
import com.insurai.platform.core.ai.domain.ExtractionParser;
import com.insurai.platform.core.ai.domain.GroundingCheck;
import com.insurai.platform.core.ai.domain.HeuristicExtractor;
import com.insurai.platform.core.ai.domain.JsonText;
import com.insurai.platform.core.ai.domain.MiniJson;
import com.insurai.platform.core.ai.domain.Parsing;
import com.insurai.platform.core.ai.domain.PromptGuard;

/**
 * Reads one document into an {@link Extraction}: a small, bounded, self-correcting loop around a language model.
 *
 * <pre>
 *   guard text -> ask the model -> strict JSON parse -> schema validation -> grounding check against the text
 *        ^                                                              |
 *        +---- repair prompt listing exactly what was wrong <-----------+   (at most maxAttempts rounds)
 * </pre>
 *
 * <p>Safeguards, each of which has a test: the document is delimited and sanitised and personal identifiers are
 * masked before the model sees it; the model has no tools; its reply is accepted only if it is valid JSON of the
 * expected shape, every value is actually present in the document (so an invented invoice number is rejected, not
 * trusted), and a second, rule-based reading is compared against it. If the model is unreachable, or never
 * produces something valid, the rule-based reading is returned instead. The loop never throws for a model fault
 * and never marks anything verified: a person does that.
 */
public final class ExtractionAgent {

    public enum Source { LLM, HEURISTIC }

    public record Outcome(Extraction extraction, Source source, int attempts, List<String> trace,
                          List<String> guardFindings) {
    }

    private final LlmClient llm;
    private final int maxAttempts;
    private final int maxChars;
    private final boolean redact;
    private final Clock clock;

    /** @param llm null to run on rule-based extraction alone */
    public ExtractionAgent(LlmClient llm, int maxAttempts, int maxChars, boolean redact, Clock clock) {
        if (maxAttempts < 1 || maxAttempts > 5) {
            throw new IllegalArgumentException("maxAttempts must be 1..5");
        }
        this.llm = llm;
        this.maxAttempts = maxAttempts;
        this.maxChars = maxChars;
        this.redact = redact;
        this.clock = clock;
    }

    public Outcome extract(String rawText, DocumentType hint) {
        PromptGuard.Guarded guarded = PromptGuard.guard(rawText, maxChars);
        String text = guarded.text();
        LocalDate today = LocalDate.now(clock);
        DocumentType type = DocumentClassifier.classify(text, hint);
        List<String> trace = new ArrayList<>();

        if (text.isBlank()) {
            trace.add("the document has no readable text");
            return new Outcome(HeuristicExtractor.extract("", type, today), Source.HEURISTIC, 0, trace,
                    guarded.findings());
        }
        if (llm == null) {
            trace.add("no language model configured; used rule-based extraction");
            return new Outcome(HeuristicExtractor.extract(text, type, today), Source.HEURISTIC, 0, trace,
                    guarded.findings());
        }

        String forModel = redact ? PromptGuard.redact(text) : text;
        String lastReply = null;
        List<String> lastErrors = List.of();
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            String user = attempt == 1 ? Prompts.extractionUser(forModel, type)
                    : Prompts.repairUser(forModel, lastReply, lastErrors);
            String reply;
            try {
                reply = llm.complete(Prompts.EXTRACTION_SYSTEM, user);
            } catch (LlmUnavailableException e) {
                trace.add("attempt " + attempt + ": model unavailable (" + e.getMessage() + "); used rule-based extraction");
                return fallback(text, type, today, attempt, trace, guarded, "the language model was unavailable");
            }
            lastReply = reply;

            Optional<String> json = JsonText.firstObject(reply);
            if (json.isEmpty()) {
                lastErrors = List.of("the reply contained no JSON object; answer with a single JSON object only");
                trace.add("attempt " + attempt + ": no JSON in the reply");
                continue;
            }
            Map<String, Object> map;
            try {
                map = MiniJson.parseObject(json.get());
            } catch (MiniJson.JsonException e) {
                lastErrors = List.of("the JSON was malformed (" + e.getMessage() + "); return strictly valid JSON");
                trace.add("attempt " + attempt + ": malformed JSON");
                continue;
            }
            ExtractionParser.Result parsed = ExtractionParser.parse(map, today);
            if (!parsed.ok()) {
                lastErrors = parsed.errors();
                trace.add("attempt " + attempt + ": failed validation (" + parsed.errors().size() + " problem(s))");
                continue;
            }
            List<String> ungrounded = GroundingCheck.verify(text, parsed.extraction());
            if (!ungrounded.isEmpty()) {
                lastErrors = ungrounded;
                trace.add("attempt " + attempt + ": values not found in the document");
                continue;
            }
            trace.add("attempt " + attempt + ": accepted");
            return new Outcome(crossCheck(parsed.extraction(), HeuristicExtractor.extract(text, type, today), type),
                    Source.LLM, attempt, trace, guarded.findings());
        }
        trace.add("no valid answer after " + maxAttempts + " attempt(s); used rule-based extraction");
        return fallback(text, type, today, maxAttempts, trace, guarded,
                "the language model's output could not be validated after " + maxAttempts + " attempt(s)");
    }

    private Outcome fallback(String text, DocumentType type, LocalDate today, int attempts, List<String> trace,
                             PromptGuard.Guarded guarded, String why) {
        Extraction e = HeuristicExtractor.extract(text, type, today).withWarning(why + "; read by pattern matching instead");
        return new Outcome(e, Source.HEURISTIC, attempts, trace, guarded.findings());
    }

    /** Two independent readers should agree. Where they don't, say so rather than pick a winner silently. */
    private static Extraction crossCheck(Extraction model, Extraction rules, DocumentType classified) {
        Extraction e = model;
        if (e.type() != classified && classified != DocumentType.OTHER) {
            e = e.withWarning("the model calls this a " + e.type().name().toLowerCase(Locale.ROOT).replace('_', ' ')
                    + " but its wording suggests a " + classified.name().toLowerCase(Locale.ROOT).replace('_', ' '));
        }
        if (e.invoiceNumber() != null && rules.invoiceNumber() != null
                && !Parsing.squash(e.invoiceNumber()).equals(Parsing.squash(rules.invoiceNumber()))) {
            e = e.withWarning("the model read invoice number " + e.invoiceNumber() + " but pattern matching found "
                    + rules.invoiceNumber());
        }
        if (e.totalAmountMinor() != null && rules.totalAmountMinor() != null
                && !e.totalAmountMinor().equals(rules.totalAmountMinor())) {
            e = e.withWarning("the model read a total of " + e.totalAmountMinor() / 100 + " but pattern matching found "
                    + rules.totalAmountMinor() / 100);
        }
        return e;
    }
}

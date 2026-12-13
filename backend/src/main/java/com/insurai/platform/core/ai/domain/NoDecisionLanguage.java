package com.insurai.platform.core.ai.domain;

import java.util.List;
import java.util.regex.Pattern;

/**
 * The AI describes; it does not decide. A model asked for a neutral summary will sometimes volunteer a verdict
 * ("this claim should be rejected", "the invoice appears fraudulent"). Text like that must never reach a
 * reviewer wearing the system's authority, so a summary containing it is discarded in favour of the factual one.
 */
public final class NoDecisionLanguage {

    private static final List<Pattern> VERDICTS = List.of(
            Pattern.compile("(?i)\\b(?:should|must|recommend(?:ed|s)?|advis(?:e|ed|es))\\b[^.\\n]{0,80}\\b(?:approv|reject|den(?:y|ied)|decline|pay\\b|paid|settle)"),
            Pattern.compile("(?i)\\b(?:is|are|appears?(?:\\s+to\\s+be)?|seems?(?:\\s+to\\s+be)?|looks?)\\s+(?:a\\s+|clearly\\s+|likely\\s+)?(?:fraud|fraudulent|fake|forged|genuine|legitimate)"),
            Pattern.compile("(?i)\\bclaim\\s+(?:is|was|should\\s+be|can\\s+be)\\s+(?:approved|rejected|denied|declined|accepted)"),
            Pattern.compile("(?i)\\b(?:i|we)\\s+(?:approve|reject|deny|decline|recommend)\\b"));

    private NoDecisionLanguage() {
    }

    public static boolean violates(String text) {
        if (text == null) {
            return false;
        }
        for (Pattern p : VERDICTS) {
            if (p.matcher(text).find()) {
                return true;
            }
        }
        return false;
    }
}

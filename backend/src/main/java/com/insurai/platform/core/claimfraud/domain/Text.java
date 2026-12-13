package com.insurai.platform.core.claimfraud.domain;

import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/** Small formatting helpers so explanations read the same everywhere. Locale-independent on purpose. */
final class Text {

    private Text() {
    }

    static String money(long minor) {
        return String.format(Locale.ROOT, "INR %,.2f", minor / 100.0);
    }

    static String refs(List<ClaimFacts.ClaimRef> refs) {
        return refs.stream().map(ClaimFacts.ClaimRef::number).collect(Collectors.joining(", "));
    }
}

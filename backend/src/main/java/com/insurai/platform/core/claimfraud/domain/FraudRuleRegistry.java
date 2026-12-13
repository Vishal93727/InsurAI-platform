package com.insurai.platform.core.claimfraud.domain;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Factory: finds the implementation for a configured rule code. New rules register here and nowhere else. */
public final class FraudRuleRegistry {

    private final Map<String, FraudRule> byCode = new LinkedHashMap<>();

    public FraudRuleRegistry(Collection<? extends FraudRule> rules) {
        for (FraudRule r : rules) {
            if (byCode.putIfAbsent(r.code(), r) != null) {
                throw new IllegalArgumentException("two rules share the code " + r.code());
            }
        }
    }

    public static FraudRuleRegistry standard() {
        return new FraudRuleRegistry(List.of(new DuplicateDocumentRule(), new RepeatedClaimsRule(),
                new UnusualAmountRule(), new InvoiceInconsistencyRule(), new SuspiciousSubmissionPatternRule()));
    }

    public Optional<FraudRule> find(String code) {
        return Optional.ofNullable(byCode.get(code));
    }

    public Collection<FraudRule> all() {
        return byCode.values();
    }
}

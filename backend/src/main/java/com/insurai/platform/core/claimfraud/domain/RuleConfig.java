package com.insurai.platform.core.claimfraud.domain;

import java.util.Map;
import java.util.regex.Pattern;

/** The tunable part of a rule: its weight, whether it is on, and its thresholds. Stored, versioned, admin-editable. */
public record RuleConfig(String code, int weight, boolean enabled, Map<String, String> params) {

    private static final Pattern CODE = Pattern.compile("[A-Z0-9_]{3,40}");

    public RuleConfig {
        if (code == null || !CODE.matcher(code).matches()) {
            throw new IllegalArgumentException("rule code must be 3-40 characters of A-Z, 0-9 and _: " + code);
        }
        if (weight < 0 || weight > 100) {
            throw new IllegalArgumentException("weight must be 0..100: " + weight);
        }
        params = params == null ? Map.of() : Map.copyOf(params);
    }

    public int intParam(String name, int fallback) {
        String v = params.get(name);
        if (v == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("parameter " + name + " of " + code + " must be an integer: " + v);
        }
    }

    public double doubleParam(String name, double fallback) {
        String v = params.get(name);
        if (v == null) {
            return fallback;
        }
        try {
            return Double.parseDouble(v.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("parameter " + name + " of " + code + " must be a number: " + v);
        }
    }

    public boolean boolParam(String name, boolean fallback) {
        String v = params.get(name);
        return v == null ? fallback : Boolean.parseBoolean(v.trim());
    }
}

package com.insurai.platform.core.ai.domain;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A strict RFC 8259 JSON parser with no dependencies.
 *
 * <p>Why not Jackson: model output is untrusted input, and the rules for handling it (what counts as valid, how
 * deep, how large) belong to the domain and must be testable without a framework. The architecture tests also
 * keep serialisation libraries out of {@code ..domain..}. Objects become {@code LinkedHashMap}, arrays
 * {@code ArrayList}, numbers {@code BigDecimal}, plus {@code String}, {@code Boolean} and {@code null}.
 *
 * <p>It is deliberately unforgiving (no comments, no trailing commas, no single quotes, no NaN); leniency about
 * <em>surrounding text</em> lives in {@link JsonText}, not here.
 */
public final class MiniJson {

    public static final int MAX_DEPTH = 32;
    public static final int MAX_CHARS = 200_000;

    public static final class JsonException extends RuntimeException {
        public JsonException(String message, int position) {
            super(message + " at position " + position);
        }
    }

    private final String s;
    private int i;

    private MiniJson(String s) {
        this.s = s;
    }

    public static Object parse(String text) {
        if (text == null) {
            throw new JsonException("no input", 0);
        }
        if (text.length() > MAX_CHARS) {
            throw new JsonException("input longer than " + MAX_CHARS + " characters", 0);
        }
        MiniJson p = new MiniJson(text);
        p.skipWhitespace();
        Object v = p.value(0);
        p.skipWhitespace();
        if (p.i != text.length()) {
            throw new JsonException("unexpected content after the value", p.i);
        }
        return v;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseObject(String text) {
        Object v = parse(text);
        if (!(v instanceof Map)) {
            throw new JsonException("expected a JSON object", 0);
        }
        return (Map<String, Object>) v;
    }

    private Object value(int depth) {
        if (depth > MAX_DEPTH) {
            throw new JsonException("nested deeper than " + MAX_DEPTH, i);
        }
        if (i >= s.length()) {
            throw new JsonException("unexpected end of input", i);
        }
        char c = s.charAt(i);
        switch (c) {
            case '{':
                return object(depth);
            case '[':
                return array(depth);
            case '"':
                return string();
            case 't':
                return literal("true", Boolean.TRUE);
            case 'f':
                return literal("false", Boolean.FALSE);
            case 'n':
                return literal("null", null);
            default:
                if (c == '-' || (c >= '0' && c <= '9')) {
                    return number();
                }
                throw new JsonException("unexpected character '" + c + "'", i);
        }
    }

    private Object literal(String word, Object value) {
        if (!s.startsWith(word, i)) {
            throw new JsonException("invalid literal", i);
        }
        i += word.length();
        return value;
    }

    private Map<String, Object> object(int depth) {
        Map<String, Object> out = new LinkedHashMap<>();
        i++; // {
        skipWhitespace();
        if (peek() == '}') {
            i++;
            return out;
        }
        while (true) {
            skipWhitespace();
            if (peek() != '"') {
                throw new JsonException("object keys must be strings", i);
            }
            String key = string();
            skipWhitespace();
            expect(':');
            skipWhitespace();
            out.put(key, value(depth + 1));
            skipWhitespace();
            char c = next();
            if (c == '}') {
                return out;
            }
            if (c != ',') {
                throw new JsonException("expected ',' or '}'", i - 1);
            }
        }
    }

    private List<Object> array(int depth) {
        List<Object> out = new ArrayList<>();
        i++; // [
        skipWhitespace();
        if (peek() == ']') {
            i++;
            return out;
        }
        while (true) {
            skipWhitespace();
            out.add(value(depth + 1));
            skipWhitespace();
            char c = next();
            if (c == ']') {
                return out;
            }
            if (c != ',') {
                throw new JsonException("expected ',' or ']'", i - 1);
            }
        }
    }

    private String string() {
        i++; // opening quote
        StringBuilder b = new StringBuilder();
        while (true) {
            if (i >= s.length()) {
                throw new JsonException("unterminated string", i);
            }
            char c = s.charAt(i++);
            if (c == '"') {
                return b.toString();
            }
            if (c < 0x20) {
                throw new JsonException("unescaped control character in string", i - 1);
            }
            if (c != '\\') {
                b.append(c);
                continue;
            }
            if (i >= s.length()) {
                throw new JsonException("unterminated escape", i);
            }
            char e = s.charAt(i++);
            switch (e) {
                case '"': b.append('"'); break;
                case '\\': b.append('\\'); break;
                case '/': b.append('/'); break;
                case 'b': b.append('\b'); break;
                case 'f': b.append('\f'); break;
                case 'n': b.append('\n'); break;
                case 'r': b.append('\r'); break;
                case 't': b.append('\t'); break;
                case 'u':
                    if (i + 4 > s.length()) {
                        throw new JsonException("short \\u escape", i);
                    }
                    int code = 0;
                    for (int k = 0; k < 4; k++) {
                        int d = Character.digit(s.charAt(i + k), 16);
                        if (d < 0) {
                            throw new JsonException("invalid \\u escape", i);
                        }
                        code = code * 16 + d;
                    }
                    i += 4;
                    b.append((char) code);
                    break;
                default:
                    throw new JsonException("invalid escape \\" + e, i - 1);
            }
        }
    }

    private BigDecimal number() {
        int start = i;
        if (peek() == '-') {
            i++;
        }
        if (peek() == '0') {
            i++;
        } else if (peek() >= '1' && peek() <= '9') {
            while (peek() >= '0' && peek() <= '9') {
                i++;
            }
        } else {
            throw new JsonException("invalid number", i);
        }
        if (peek() == '.') {
            i++;
            int digits = 0;
            while (peek() >= '0' && peek() <= '9') {
                i++;
                digits++;
            }
            if (digits == 0) {
                throw new JsonException("digits required after '.'", i);
            }
        }
        if (peek() == 'e' || peek() == 'E') {
            i++;
            if (peek() == '+' || peek() == '-') {
                i++;
            }
            int digits = 0;
            while (peek() >= '0' && peek() <= '9') {
                i++;
                digits++;
            }
            if (digits == 0) {
                throw new JsonException("digits required in exponent", i);
            }
        }
        String text = s.substring(start, i);
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException e) {
            throw new JsonException("invalid number", start);
        }
    }

    private void skipWhitespace() {
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                i++;
            } else {
                break;
            }
        }
    }

    private char peek() {
        return i < s.length() ? s.charAt(i) : '\0';
    }

    private char next() {
        if (i >= s.length()) {
            throw new JsonException("unexpected end of input", i);
        }
        return s.charAt(i++);
    }

    private void expect(char c) {
        if (next() != c) {
            throw new JsonException("expected '" + c + "'", i - 1);
        }
    }
}

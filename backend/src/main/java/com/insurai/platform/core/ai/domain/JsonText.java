package com.insurai.platform.core.ai.domain;

import java.util.Optional;

/**
 * Finds the JSON object in a chat model's reply. Models wrap answers in markdown fences, add "Sure, here is..."
 * before them, or trail an explanation after. This pulls out the first balanced {@code {...}} so
 * {@link MiniJson} can stay strict.
 */
public final class JsonText {

    private JsonText() {
    }

    public static Optional<String> firstObject(String reply) {
        if (reply == null) {
            return Optional.empty();
        }
        String text = reply.strip();
        int fence = text.indexOf("```");
        if (fence >= 0) {
            int bodyStart = text.indexOf('\n', fence);
            int close = bodyStart < 0 ? -1 : text.indexOf("```", bodyStart);
            if (bodyStart >= 0 && close > bodyStart) {
                text = text.substring(bodyStart + 1, close);
            }
        }
        int start = text.indexOf('{');
        if (start < 0) {
            return Optional.empty();
        }
        int depth = 0;
        boolean inString = false;
        for (int k = start; k < text.length(); k++) {
            char c = text.charAt(k);
            if (inString) {
                if (c == '\\') {
                    k++;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return Optional.of(text.substring(start, k + 1));
                }
            }
        }
        return Optional.empty();
    }
}

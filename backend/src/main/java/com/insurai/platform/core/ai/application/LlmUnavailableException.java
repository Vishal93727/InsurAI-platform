package com.insurai.platform.core.ai.application;

/** The model is down, slow, or refused. Never a reason to fail a claim: callers fall back to rule-based reading. */
public class LlmUnavailableException extends RuntimeException {

    public LlmUnavailableException(String message) {
        super(message);
    }

    public LlmUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}

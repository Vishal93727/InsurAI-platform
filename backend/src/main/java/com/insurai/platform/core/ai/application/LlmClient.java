package com.insurai.platform.core.ai.application;

/**
 * The only thing the platform needs from a language model: text in, text out. Providers (Ollama, OpenAI, a test
 * fake) are adapters behind this, so changing provider never touches the extraction logic.
 */
public interface LlmClient {

    /** @throws LlmUnavailableException when the model cannot be reached or does not answer in time */
    String complete(String system, String user);
}

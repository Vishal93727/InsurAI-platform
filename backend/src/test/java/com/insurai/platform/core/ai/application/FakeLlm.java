package com.insurai.platform.core.ai.application;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/** A scriptable model: replays canned replies (or failures) and records every prompt it was given. */
final class FakeLlm implements LlmClient {

    private final Deque<Object> script = new ArrayDeque<>();
    private Object last = "";
    final List<String> systems = new ArrayList<>();
    final List<String> users = new ArrayList<>();

    FakeLlm reply(String text) {
        script.add(text);
        return this;
    }

    FakeLlm fail(String why) {
        script.add(new LlmUnavailableException(why));
        return this;
    }

    @Override
    public String complete(String system, String user) {
        systems.add(system);
        users.add(user);
        Object next = script.isEmpty() ? last : script.poll();
        last = next;
        if (next instanceof RuntimeException) {
            throw (RuntimeException) next;
        }
        return (String) next;
    }

    int calls() {
        return users.size();
    }
}

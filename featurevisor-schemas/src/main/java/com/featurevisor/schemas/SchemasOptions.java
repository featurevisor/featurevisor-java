package com.featurevisor.schemas;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Options for every schema of a {@link Schemas} instance: a message per issue
 * code, used where neither a form nor a schema words the issue, and a
 * translator that every issue's message passes through last.
 */
public final class SchemasOptions {
    private final Map<String, Object> messages = new LinkedHashMap<>();
    private IssueTranslator translator;

    /** A template such as {@code "Use at least {minLength} characters"} for an issue code. */
    public SchemasOptions message(String code, String template) {
        messages.put(code, template);
        return this;
    }

    /** A message in code for an issue code. */
    public SchemasOptions message(String code, Message message) {
        messages.put(code, message);
        return this;
    }

    /** The last step for every issue's message. */
    public SchemasOptions translate(IssueTranslator translator) {
        this.translator = translator;
        return this;
    }

    private final Map<String, Object> messagesView = Collections.unmodifiableMap(messages);

    Map<String, Object> getMessages() { return messagesView; }

    IssueTranslator getTranslator() { return translator; }
}

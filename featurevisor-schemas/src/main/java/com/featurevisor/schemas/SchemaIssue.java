package com.featurevisor.schemas;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** One problem with a value, with what an application needs to word it. */
public final class SchemaIssue {
    private final String message;
    private final List<Object> path;
    private final String code;
    private final Map<String, Object> params;
    private final String schema;
    private final String mutation;

    SchemaIssue(String message, List<Object> path, String code, Map<String, Object> params, String schema, String mutation) {
        this.message = message;
        this.path = Collections.unmodifiableList(path);
        this.code = code;
        this.params = Collections.unmodifiableMap(params);
        this.schema = schema;
        this.mutation = mutation;
    }

    /** The message, from the form's, the schema's or the application's messages, or the default. */
    public String getMessage() { return message; }

    /** Where the issue is in the value: keys as strings and list indexes as integers. Empty for the value itself. */
    public List<Object> getPath() { return path; }

    /** What went wrong, such as {@code required}, {@code minLength} or {@code refine}. */
    public String getCode() { return code; }

    /** What a message can name, such as {@code minLength} and {@code length}, and the field's {@code title}. */
    public Map<String, Object> getParams() { return params; }

    /** The key of the schema validated, such as {@code signUp}. */
    public String getSchema() { return schema; }

    /** The key of the mutation that set or changed the rule, or null when none did. */
    public String getMutation() { return mutation; }

    /** The path as a field name with dots, such as {@code items.0.name}. */
    public String getField() { return Paths.format(path); }

    SchemaIssue withMessage(String text) {
        return new SchemaIssue(text, path, code, params, schema, mutation);
    }

    SchemaIssue withMutation(String key) {
        return new SchemaIssue(message, path, code, params, schema, key);
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof SchemaIssue)) return false;
        SchemaIssue issue = (SchemaIssue) other;
        return message.equals(issue.message) && path.equals(issue.path) && code.equals(issue.code)
            && params.equals(issue.params) && schema.equals(issue.schema) && Objects.equals(mutation, issue.mutation);
    }

    @Override
    public int hashCode() { return Objects.hash(message, path, code, params, schema, mutation); }

    @Override
    public String toString() {
        return (path.isEmpty() ? "" : getField() + ": ") + message + " (" + code + ")";
    }
}

package com.featurevisor.schemas;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * One problem with a value, with what an application needs to word it. Jackson writes it as JavaScript's
 * issue is, {@code {"message", "path", "code", "params", "schema", "mutation"?}}.
 */
@JsonPropertyOrder({"message", "path", "code", "params", "schema", "mutation"})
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
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public String getMutation() { return mutation; }

    /** The path as a field name with dots, such as {@code items.0.name}. */
    @JsonIgnore
    public String getField() { return Paths.format(path); }

    /**
     * An issue of the application's own, such as {@code "That email is registered"} from a unique index, to
     * merge with a result's, {@link Schemas#orderIssues order} and {@link Schemas#flattenIssues flattenIssues}. Its schema
     * is empty and its params are.
     */
    public static SchemaIssue of(List<?> path, String code, String message) {
        return new SchemaIssue(message, new ArrayList<Object>(path), code, new LinkedHashMap<>(), "", null);
    }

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

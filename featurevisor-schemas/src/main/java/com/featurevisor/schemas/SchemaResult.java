package com.featurevisor.schemas;

import com.featurevisor.sdk.ConditionReader;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** What validating a value found: the value when it passes, or its issues. */
public final class SchemaResult {
    private final Object value;
    private final List<SchemaIssue> issues;

    SchemaResult(Object value, List<SchemaIssue> issues) {
        // The marker for no value is the package's own, so a field that is not there answers with null.
        this.value = value == ConditionReader.ABSENT ? null : value;
        this.issues = issues.isEmpty() ? Collections.<SchemaIssue>emptyList() : Collections.unmodifiableList(issues);
    }

    /** Whether there are no issues. */
    @JsonIgnore
    public boolean isValid() { return issues.isEmpty(); }

    /** The issues found, empty when the value passes. */
    @JsonIgnore
    public List<SchemaIssue> getIssues() { return issues; }

    /**
     * The value to send or store when it passed: the value as the rules read it, without fields that are
     * excluded or blank, and with text trimmed where the schema says, so nothing in it went unchecked. A
     * value they read as it is comes back as it was given, a request object included, and one they change
     * comes back as the maps and lists the package works with, never changing the one given. The value as
     * it was given when it did not pass.
     */
    @JsonIgnore
    public Object getValue() { return value; }

    /**
     * What Jackson writes, as the JavaScript package's result is: {@code {"value": ...}} when it passes and
     * {@code {"issues": [...]}} when it does not, and nothing else.
     */
    @JsonValue
    Map<String, Object> toJson() {
        Map<String, Object> json = new LinkedHashMap<>();
        if (issues.isEmpty()) json.put("value", value);
        else json.put("issues", issues);
        return json;
    }

    /** The issues by field, for showing them next to inputs or in an error response. */
    public FlattenedIssues getFlattened() { return FlattenedIssues.of(issues); }

    @Override
    public String toString() {
        return isValid() ? "SchemaResult{valid}" : "SchemaResult" + issues;
    }
}

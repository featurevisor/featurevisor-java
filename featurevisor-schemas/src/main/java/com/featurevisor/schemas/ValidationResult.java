package com.featurevisor.schemas;

import java.util.Collections;
import java.util.List;

/** What validating a value found: the value when it passes, or its issues. */
public final class ValidationResult {
    private final Object value;
    private final List<SchemaIssue> issues;

    ValidationResult(Object value, List<SchemaIssue> issues) {
        this.value = value;
        this.issues = Collections.unmodifiableList(issues);
    }

    public boolean isValid() { return issues.isEmpty(); }

    /** The issues found, empty when the value passes. */
    public List<SchemaIssue> getIssues() { return issues; }

    /** The value as it was given, whether or not it passed. */
    public Object getValue() { return value; }

    /** The issues by field, for showing them next to inputs or in an error response. */
    public FlattenedIssues flatten() { return FlattenedIssues.of(issues); }

    @Override
    public String toString() {
        return isValid() ? "ValidationResult{valid}" : "ValidationResult" + issues;
    }
}

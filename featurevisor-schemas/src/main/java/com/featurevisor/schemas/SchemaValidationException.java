package com.featurevisor.schemas;

import java.util.List;

/** Thrown by {@code parse} when a value fails, with the issues found. */
public class SchemaValidationException extends RuntimeException {
    private final String schema;
    private final List<SchemaIssue> issues;

    SchemaValidationException(String schema, List<SchemaIssue> issues) {
        super((schema + ": " + (issues.size() == 1 ? "1 issue" : issues.size() + " issues") + ". "
            + (issues.isEmpty() ? "" : issues.get(0).getMessage())).trim());
        this.schema = schema;
        this.issues = issues;
    }

    /** The key of the schema validated, such as {@code signUp}. */
    public String getSchema() { return schema; }

    public List<SchemaIssue> getIssues() { return issues; }

    /** The issues by field, for an error response. */
    public FlattenedIssues flatten() { return FlattenedIssues.of(issues); }
}

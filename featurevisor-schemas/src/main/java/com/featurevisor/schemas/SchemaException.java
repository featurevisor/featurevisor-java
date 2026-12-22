package com.featurevisor.schemas;

import java.util.List;

/** Thrown by {@code parse} when a value fails, with the issues found. */
public class SchemaException extends RuntimeException {
    private final String schema;
    private final List<SchemaIssue> issues;

    SchemaException(String schema, List<SchemaIssue> issues) {
        super((schema + ": " + (issues.size() == 1 ? "1 issue" : issues.size() + " issues") + ". "
            + (issues.isEmpty() ? "" : issues.get(0).getMessage())).trim());
        this.schema = schema;
        this.issues = issues;
    }

    /** The key of the schema validated, such as {@code signUp}. */
    public String getSchema() { return schema; }

    /** Every issue found. */
    public List<SchemaIssue> getIssues() { return issues; }

    /** The issues by field, for an error response. */
    public FlattenedIssues getFlattened() { return FlattenedIssues.of(issues); }
}

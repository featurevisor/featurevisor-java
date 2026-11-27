package com.featurevisor.schemas;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Issues' messages grouped by field, in the shape of Zod's {@code flattenError}. */
public final class FlattenedIssues {
    private final List<String> formErrors;
    private final Map<String, List<String>> fieldErrors;

    private FlattenedIssues(List<String> formErrors, Map<String, List<String>> fieldErrors) {
        this.formErrors = Collections.unmodifiableList(formErrors);
        this.fieldErrors = Collections.unmodifiableMap(fieldErrors);
    }

    static FlattenedIssues of(List<SchemaIssue> issues) {
        List<String> form = new ArrayList<>();
        Map<String, List<String>> fields = new LinkedHashMap<>();
        for (SchemaIssue issue : issues) {
            if (issue.getPath().isEmpty()) form.add(issue.getMessage());
            else fields.computeIfAbsent(issue.getField(), key -> new ArrayList<>()).add(issue.getMessage());
        }
        fields.replaceAll((key, messages) -> Collections.unmodifiableList(messages));
        return new FlattenedIssues(form, fields);
    }

    /** Messages about the value as a whole. */
    public List<String> getFormErrors() { return formErrors; }

    /** Messages by field name with dots, such as {@code displayName} or {@code items.0.name}. */
    public Map<String, List<String>> getFieldErrors() { return fieldErrors; }
}

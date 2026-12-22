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

    static FlattenedIssues of(List<? extends SchemaIssue> issues) {
        List<String> form = new ArrayList<>();
        Map<String, List<String>> fields = new LinkedHashMap<>();
        for (SchemaIssue issue : issues) {
            if (issue.getPath().isEmpty()) form.add(issue.getMessage());
            else fields.computeIfAbsent(issue.getField(), key -> new ArrayList<>()).add(issue.getMessage());
        }
        fields.replaceAll((key, messages) -> Collections.unmodifiableList(messages));
        return new FlattenedIssues(form, fields);
    }

    /** Issues in the order of the form: see {@link Schemas#orderIssues}. */
    static List<SchemaIssue> order(List<SchemaIssue> issues, SchemaHandle handle) {
        Map<SchemaHandle, List<String>> names = new java.util.IdentityHashMap<>();
        List<Object[]> ranked = new ArrayList<>();
        for (int index = 0; index < issues.size(); index++) {
            ranked.add(new Object[] {issues.get(index), index, rank(issues.get(index), handle, names)});
        }
        ranked.sort((first, second) -> {
            List<Long> one = rankOf(first);
            List<Long> other = rankOf(second);
            int length = Math.min(one.size(), other.size());
            for (int index = 0; index < length; index++) {
                if (!one.get(index).equals(other.get(index))) return Long.compare(one.get(index), other.get(index));
            }
            // A place before the places inside it, and otherwise the order they came in.
            return one.size() != other.size() ? Integer.compare(one.size(), other.size()) : Integer.compare((Integer) first[1], (Integer) second[1]);
        });
        List<SchemaIssue> ordered = new ArrayList<>();
        for (Object[] each : ranked) ordered.add((SchemaIssue) each[0]);
        return Collections.unmodifiableList(ordered);
    }

    @SuppressWarnings("unchecked")
    private static List<Long> rankOf(Object[] ranked) {
        return (List<Long>) ranked[2];
    }

    /** Past every field the schema describes, where nothing below is ordered. */
    private static final long LAST = Long.MAX_VALUE;

    private static List<Long> rank(SchemaIssue issue, SchemaHandle handle, Map<SchemaHandle, List<String>> names) {
        List<Long> rank = new ArrayList<>();
        SchemaHandle at = handle;
        for (Object step : issue.getPath()) {
            if (step instanceof Integer) {
                rank.add(((Integer) step).longValue());
                at = at == null ? null : at.field(String.valueOf(step));
                continue;
            }
            int position = -1;
            if (at != null) {
                List<String> keys = names.get(at);
                if (keys == null) {
                    keys = new ArrayList<>();
                    for (SchemaHandle field : at.getFields()) keys.add(field.getName());
                    names.put(at, keys);
                }
                position = keys.indexOf(String.valueOf(step));
            }
            if (position == -1) {
                rank.add(LAST);
                at = null;
            } else {
                rank.add((long) position);
                at = at.getFields().get(position);
            }
        }
        return rank;
    }

    /** Messages about the value as a whole. */
    public List<String> getFormErrors() { return formErrors; }

    /** Messages by field name with dots, such as {@code displayName} or {@code items.0.name}. */
    public Map<String, List<String>> getFieldErrors() { return fieldErrors; }

    @Override
    public boolean equals(Object other) {
        return other instanceof FlattenedIssues && formErrors.equals(((FlattenedIssues) other).formErrors)
            && fieldErrors.equals(((FlattenedIssues) other).fieldErrors);
    }

    @Override
    public int hashCode() { return 31 * formErrors.hashCode() + fieldErrors.hashCode(); }

    /** As JSON, {@code {"formErrors":[...],"fieldErrors":{...}}}, which is what Jackson writes for it. */
    @Override
    public String toString() {
        Map<String, Object> both = new LinkedHashMap<>();
        both.put("formErrors", formErrors);
        both.put("fieldErrors", fieldErrors);
        return Json.stringify(both);
    }
}

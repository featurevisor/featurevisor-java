package com.featurevisor.schemas;

import com.featurevisor.cli.SchemaSpecValidator;
import com.featurevisor.sdk.Featurevisor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Lets the SDK's CLI run schema specs, found through {@link java.util.ServiceLoader}. */
public final class CliSchemaSpecValidator implements SchemaSpecValidator {
    /** The constraints of a field as a spec names them, only those it has. */
    private static Map<String, Object> described(FieldConstraints constraints) {
        Map<String, Object> described = new LinkedHashMap<>();
        if (constraints.isRequired()) described.put("required", true);
        if (constraints.getMinLength() != null) described.put("minLength", constraints.getMinLength());
        if (constraints.getMaxLength() != null) described.put("maxLength", constraints.getMaxLength());
        if (constraints.getMin() != null) described.put("min", constraints.getMin());
        if (constraints.getMax() != null) described.put("max", constraints.getMax());
        if (constraints.getStep() != null) described.put("step", constraints.getStep());
        if (constraints.isMultiple()) described.put("multiple", true);
        if (constraints.getMinItems() != null) described.put("minItems", constraints.getMinItems());
        if (constraints.getMaxItems() != null) described.put("maxItems", constraints.getMaxItems());
        return described;
    }

    /**
     * Whether each step of a path leads somewhere, so a misspelt one does not read as a field with no
     * constraints. Text is a key the value holds, a field the object lists, or a key whose values the schema
     * describes. A number is a row the value holds, or any row of a list, since a form can add it.
     */
    private static boolean namesField(SchemaHandle view, Object value, List<?> path) {
        SchemaHandle at = view;
        Object held = value;
        for (Object step : path) {
            SchemaHandle next;
            boolean holds;
            if (step instanceof Number) {
                double row = ((Number) step).doubleValue();
                if (row != Math.rint(row) || row < 0 || row > 999999999) return false;
                holds = held instanceof List && row < ((List<?>) held).size();
                if (!holds && at.getRenderAs() != RenderAs.LIST && at.getRenderAs() != RenderAs.MULTISELECT) return false;
                next = at.field((int) row);
                held = holds ? ((List<?>) held).get((int) row) : null;
            } else {
                String key = String.valueOf(step);
                holds = held instanceof Map && ((Map<?, ?>) held).containsKey(key);
                next = at.child(key);
                if (!holds && !at.getFieldKeys().contains(key) && next.getRenderAs() == null) return false;
                held = holds ? ((Map<?, ?>) held).get(key) : null;
            }
            at = next;
        }
        return true;
    }

    /**
     * A field's constraints as a form reads them from a view: the object holding it lists them by key, so a
     * row's field reads its row's, and the value itself has its own.
     */
    private static Map<String, Object> constraintsAt(SchemaHandle view, Object value, Object path) {
        if (!(path instanceof List)) {
            throw new IllegalArgumentException("A `path` in expectedConstraints is a list, such as [address, city], not "
                + Json.stringify(path) + ".");
        }
        List<?> steps = (List<?>) path;
        if (!namesField(view, value, steps)) return null;
        // An object lists its fields' constraints, and has none of its own.
        if (steps.isEmpty()) return view.getRenderAs() == RenderAs.OBJECT ? new LinkedHashMap<>() : described(view.getConstraints());
        Object last = steps.get(steps.size() - 1);
        if (last instanceof Number) return new LinkedHashMap<>();
        // Walked by keys and indexes, never by a path joined with dots, so a key that holds one is a key.
        SchemaHandle parent = view;
        for (Object step : steps.subList(0, steps.size() - 1)) {
            parent = step instanceof Number ? parent.field(((Number) step).intValue()) : parent.child(String.valueOf(step));
        }
        Object found = parent.getRenderAs() == RenderAs.OBJECT ? byField(parent).get(String.valueOf(last)) : null;
        return found instanceof Map ? Json.map(found) : new LinkedHashMap<>();
    }

    private static Map<String, Object> byField(SchemaHandle handle) {
        Map<String, Object> byField = new LinkedHashMap<>();
        handle.getFieldConstraints().forEach((field, constraints) -> byField.put(field, described(constraints)));
        return byField;
    }

    @Override
    public List<Map<String, Object>> constraints(Featurevisor f, String schema, Object value, List<Object> paths) {
        Schemas schemas = Schemas.create(f);
        try {
            SchemaHandle view = schemas.get(schema).withInput(value);
            List<Map<String, Object>> found = new ArrayList<>();
            for (Object path : paths) found.add(constraintsAt(view, value, path));
            return found;
        } finally {
            schemas.close();
        }
    }

    /**
     * The fields a view leaves out, as {@code expectedExcluded} lists them: every field of each object the value
     * holds, the root included, and each key it holds besides, such as one of another variant, and each row of each
     * list it holds. An excluded field is listed, and nothing inside it. A field the value lacks is listed when
     * excluded, but an object or a list it lacks is not walked.
     */
    private static void excludedIn(SchemaHandle handle, Object value, List<Object> path, List<List<Object>> found) {
        boolean isObject = value instanceof Map;
        if (value instanceof List && handle.getRenderAs() == RenderAs.LIST) {
            List<?> rows = (List<?>) value;
            for (int index = 0; index < rows.size(); index++) {
                Object row = rows.get(index);
                if (!(row instanceof Map || row instanceof List)) continue;
                List<Object> at = new ArrayList<>(path);
                at.add(index);
                excludedIn(handle.field(index), row, at, found);
            }
        } else if (isObject || path.isEmpty()) {
            List<String> keys = new ArrayList<>(handle.getFieldKeys());
            if (isObject) for (Object key : ((Map<?, ?>) value).keySet()) if (!keys.contains(String.valueOf(key))) keys.add(String.valueOf(key));
            for (String key : keys) {
                SchemaHandle child = handle.child(key);
                Object own = isObject ? ((Map<?, ?>) value).get(key) : null;
                List<Object> at = new ArrayList<>(path);
                at.add(key);
                if (child.isExcluded()) found.add(at);
                else if (own instanceof Map || own instanceof List) excludedIn(child, own, at, found);
            }
        }
    }

    @Override
    public List<List<Object>> excluded(Featurevisor f, String schema, Object value) {
        Schemas schemas = Schemas.create(f);
        try {
            List<List<Object>> found = new ArrayList<>();
            excludedIn(schemas.get(schema).withInput(value), value, new ArrayList<>(), found);
            return found;
        } finally {
            schemas.close();
        }
    }

    @Override
    public List<Map<String, Object>> validate(Featurevisor f, String schema, Object value) {
        Schemas schemas = Schemas.create(f);
        try {
            List<Map<String, Object>> issues = new ArrayList<>();
            for (SchemaIssue issue : schemas.validate(schema, value).getIssues()) {
                // An issue as a test result shows it, without the schema key every issue repeats.
                Map<String, Object> described = new LinkedHashMap<>();
                described.put("path", issue.getPath());
                described.put("code", issue.getCode());
                if (issue.getMutation() != null) described.put("mutation", issue.getMutation());
                described.put("message", issue.getMessage());
                described.put("params", issue.getParams());
                issues.add(described);
            }
            return issues;
        } finally {
            schemas.close();
        }
    }
}

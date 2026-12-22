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
        return described;
    }

    /**
     * A field's constraints as a form reads them from a view: the object holding it lists them by key, so a
     * row's field reads its row's, and the value itself has its own.
     */
    private static Map<String, Object> constraintsAt(SchemaHandle view, Object path) {
        if (!(path instanceof List)) {
            throw new IllegalArgumentException("A `path` in expectedConstraints is a list, such as [address, city], not "
                + Json.stringify(path) + ".");
        }
        List<?> steps = (List<?>) path;
        // An object lists its fields' constraints, and has none of its own.
        if (steps.isEmpty()) return view.getRenderAs() == RenderAs.OBJECT ? new LinkedHashMap<>() : described(view.getConstraints());
        Object last = steps.get(steps.size() - 1);
        if (last instanceof Number) return new LinkedHashMap<>();
        SchemaHandle parent = view;
        if (steps.size() > 1) {
            StringBuilder field = new StringBuilder();
            for (Object step : steps.subList(0, steps.size() - 1)) field.append(field.length() == 0 ? "" : ".").append(step);
            parent = view.field(field.toString());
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
            for (Object path : paths) found.add(constraintsAt(view, path));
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

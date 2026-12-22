package com.featurevisor.schemas;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** How the tests that compare with JavaScript's answers write a handle's members, as the fixtures record them. */
final class Members {
    private static final ObjectMapper JSON = new ObjectMapper();

    private Members() {}

    static Map<String, Object> constraints(FieldConstraints constraints) {
        Map<String, Object> map = new LinkedHashMap<>();
        if (constraints.isRequired()) map.put("required", true);
        if (constraints.getMinLength() != null) map.put("minLength", constraints.getMinLength());
        if (constraints.getMaxLength() != null) map.put("maxLength", constraints.getMaxLength());
        if (constraints.getMin() != null) map.put("min", constraints.getMin());
        if (constraints.getMax() != null) map.put("max", constraints.getMax());
        if (constraints.getStep() != null) map.put("step", constraints.getStep());
        if (constraints.isMultiple()) map.put("multiple", true);
        if (constraints.getMinItems() != null) map.put("minItems", constraints.getMinItems());
        if (constraints.getMaxItems() != null) map.put("maxItems", constraints.getMaxItems());
        return map;
    }

    static List<Object> options(List<SchemaOption> options) {
        List<Object> list = new ArrayList<>();
        for (SchemaOption option : options) list.add(option.asMap());
        return list;
    }

    /** An object's constraints or options are by field, and any other value's are its own, as JavaScript's members are. */
    static Object constraintsOf(SchemaHandle handle) {
        if (handle.getRenderAs() != RenderAs.OBJECT) return constraints(handle.getConstraints());
        Map<String, Object> byField = new LinkedHashMap<>();
        handle.getFieldConstraints().forEach((field, value) -> byField.put(field, constraints(value)));
        return byField;
    }

    static Object optionsOf(SchemaHandle handle) {
        if (handle.getRenderAs() != RenderAs.OBJECT) return options(handle.getOptions());
        Map<String, Object> byField = new LinkedHashMap<>();
        handle.getFieldOptions().forEach((field, list) -> byField.put(field, options(list)));
        return byField;
    }

    static Map<String, Object> progress(SchemaProgress progress) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("required", progress.getRequired());
        map.put("missing", progress.getMissing());
        return map;
    }

    /** JSON text with keys sorted and numbers as JavaScript writes them, so values compare by what they mean. */
    static String canonical(Object value) {
        Object plain = value instanceof JsonNode ? JSON.convertValue(value, Object.class) : value;
        return Json.stringify(sorted(plain));
    }

    /** The same, with a list's items in sorted order, for answers no order is promised for. */
    static String unordered(List<?> items) {
        List<String> texts = new ArrayList<>();
        for (Object item : items) texts.add(canonical(item));
        java.util.Collections.sort(texts);
        return texts.toString();
    }

    static Object sorted(Object value) {
        if (value instanceof Map) {
            Map<String, Object> sorted = new TreeMap<>();
            ((Map<?, ?>) value).forEach((key, item) -> sorted.put(String.valueOf(key), sorted(item)));
            return sorted;
        }
        if (value instanceof List) {
            List<Object> list = new ArrayList<>();
            for (Object item : (List<?>) value) list.add(sorted(item));
            return list;
        }
        return value;
    }
}

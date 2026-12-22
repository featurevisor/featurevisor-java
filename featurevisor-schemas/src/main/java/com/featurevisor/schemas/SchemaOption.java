package com.featurevisor.schemas;

import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A choice a field allows, as its value with what the schema says about it,
 * such as its {@code title}, or one an option source found. Jackson writes it as
 * JavaScript's option, {@code {"value", "title"?, ...}}.
 */
public final class SchemaOption {
    private final Object value;
    private final Map<String, Object> fields;

    SchemaOption(Object value, Map<String, Object> entry) {
        Map<String, Object> fields = new LinkedHashMap<>();
        // The value first, as a console shows it, and never one an entry gives.
        fields.put("value", value);
        if (entry != null) entry.forEach((key, item) -> { if (!"value".equals(key)) fields.put(key, item); });
        this.value = value;
        this.fields = Collections.unmodifiableMap(fields);
    }

    /** The value the field takes. */
    public Object getValue() { return value; }

    /** Its {@code title}, or null without one. */
    public String getTitle() {
        Object title = fields.get("title");
        return title instanceof String ? (String) title : null;
    }

    /** One of what the schema or the source says about the choice, such as {@code description}. */
    public Object get(String field) { return fields.get(field); }

    /** The value and everything said about it, {@code value} first. */
    @JsonValue
    public Map<String, Object> asMap() { return fields; }

    @Override
    public boolean equals(Object other) {
        return other instanceof SchemaOption && Json.same(fields, ((SchemaOption) other).fields);
    }

    @Override
    public int hashCode() { return String.valueOf(value).hashCode(); }

    @Override
    public String toString() { return "SchemaOption" + fields; }
}

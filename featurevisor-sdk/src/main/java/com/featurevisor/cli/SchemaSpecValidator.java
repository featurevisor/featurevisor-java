package com.featurevisor.cli;

import com.featurevisor.sdk.Featurevisor;
import java.util.List;
import java.util.Map;

/**
 * Validates a value with a schema of an instance's datafile, for the CLI's schema
 * specs. featurevisor-schemas provides it as a service, so the CLI runs schema
 * specs when that package is on the classpath, without this SDK depending on it.
 */
public interface SchemaSpecValidator {
    /**
     * The issues found, each a map of {@code path}, {@code code}, {@code mutation}
     * when a mutation set the rule, {@code message} and {@code params}, in the
     * order validation found them. Empty when the value is valid.
     */
    List<Map<String, Object>> validate(Featurevisor f, String schema, Object value);

    /**
     * The constraints the schema's handle gives each field a spec expects, read through the handle
     * {@code withInput} makes for the value: for each path, a list of object keys and list indexes
     * with an empty one for the value itself, a map of {@code required}, {@code minLength},
     * {@code maxLength}, {@code min}, {@code max}, {@code step} and {@code multiple}, with only those
     * the field has. A provider from before expected constraints throws, and the spec fails saying so.
     */
    default List<Map<String, Object>> constraints(Featurevisor f, String schema, Object value, List<Object> paths) {
        throw new UnsupportedOperationException("This featurevisor-schemas cannot read expected constraints");
    }
}

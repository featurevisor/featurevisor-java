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
     * {@code maxLength}, {@code min}, {@code max}, {@code step}, {@code multiple}, {@code minItems} and
     * {@code maxItems}, with only those
     * the field has, and null for a path that names no field. A provider from before expected constraints throws, and the spec fails saying so.
     */
    default List<Map<String, Object>> constraints(Featurevisor f, String schema, Object value, List<Object> paths) {
        throw new UnsupportedOperationException("This featurevisor-schemas cannot read expected constraints");
    }

    /**
     * The fields the view of the value leaves out, as a spec's {@code expectedExcluded} lists them, each a path of
     * object keys and list indexes. Walked from the root, for each object the keys are the handle's fields in
     * order and then the value's own keys besides them, an excluded one is listed and not entered, any other is
     * entered when its value is an object or a list, and each row of a list is walked as its index. A provider
     * from before it throws, and the spec fails saying so.
     */
    default List<List<Object>> excluded(Featurevisor f, String schema, Object value) {
        throw new UnsupportedOperationException("This featurevisor-schemas cannot read expected excluded fields");
    }
}

package com.featurevisor.schemas;

import java.util.Map;

/** Schemas of the current datafile by key, compiled, with the caches of mutated rules. */
interface Resolver {
    /** A compiled schema and its node, or null when the datafile has none. */
    Resolved resolve(String key);

    /** A schema's node, without compiling it, for what reads a node: references, annotations and messages. */
    Map<String, Object> node(String key);

    /** Reports, once per datafile revision, a value nested too many references deep, which fails closed. */
    void referenceTooDeep(String schema);

    /** A node's rules with a combination of its mutations applied, the same object for the same combination. */
    Map<String, Object> mutated(Map<String, Object> node, String id, java.util.function.Supplier<Map<String, Object>> make);

    /** Reports, once per datafile revision, a pattern Java cannot compile, which fails every value. */
    void unsupportedPattern(String pattern);

    /** Reports, once per schema and datafile revision, mutations whose operations cannot be applied, which fail the value. */
    void mutationFailed(String schema, RuntimeException error);

    /** Reports, once per schema and check and datafile revision, a check or lookup that threw or completed exceptionally. */
    void checkFailed(String schema, String check, String path, Throwable error);

    final class Resolved {
        final Map<String, Object> node;
        final Validator validate;

        Resolved(Map<String, Object> node, Validator validate) {
            this.node = node;
            this.validate = validate;
        }
    }
}

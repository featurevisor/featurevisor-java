package com.featurevisor.schemas;

import com.featurevisor.sdk.ConditionReader;
import java.util.Map;

/** Schemas of the current datafile by key, compiled, with the matcher conditions use and the caches of mutated rules. */
interface Resolver {
    /** A compiled schema and its node, or null when the datafile has none. */
    Resolved resolve(String key);

    /** A schema's node, without compiling it, for what reads a node: references, annotations and messages. */
    Map<String, Object> node(String key);

    /** Reports, once, a schema that follows references deeper than any value can need, which fails the value. */
    void referenceTooDeep(String schema);

    /** Answers conditions with the SDK's engine, for the schema being validated. */
    boolean match(Object conditions, Map<String, Object> context, ConditionReader input, String schema);

    /** A node's rules with a combination of its mutations applied, the same object for the same combination. */
    Map<String, Object> mutated(Map<String, Object> node, String id, java.util.function.Supplier<Map<String, Object>> make);

    /** Reports, once, a pattern Java cannot compile, which fails every value. */
    void unsupportedPattern(String pattern);

    /** Reports, once per schema, mutations whose operations cannot be applied, which fail the value. */
    void mutationFailed(String schema, RuntimeException error);

    final class Resolved {
        final Map<String, Object> node;
        final Validator validate;

        Resolved(Map<String, Object> node, Validator validate) {
            this.node = node;
            this.validate = validate;
        }
    }
}

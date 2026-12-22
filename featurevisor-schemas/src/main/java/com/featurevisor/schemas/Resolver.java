package com.featurevisor.schemas;

import java.util.Map;

/** Schemas of the current datafile by key, compiled, with the caches of mutated rules. */
interface Resolver {
    /** A compiled schema and its node, or null when the datafile has none. */
    Resolved resolve(String key);

    /** A schema's node, without compiling it, for what reads a node: references, annotations and messages. */
    Map<String, Object> node(String key);

    /** A number that changes when any schema does, for what is worked out from the schemas a node references. */
    int edition();

    /** A node's validator, compiled once for the node. */
    Validator compile(Object node);

    /** What a node's branches led to, by the node, until any schema changes. */
    Generations<Variants.Known> variants();

    /** Each reference's schema with its overrides, by the reference, until two datafile changes pass. */
    Generations<Engine.Use> uses();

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

    /** Reports, once per datafile revision, a keyword or a format from a newer release, which fails the values it applies to. */
    void keywordUnsupported(String schema, String keyword, String format);

    /** The first construct in conditions the SDK does not know, in words, or null. */
    String unsupportedCondition(Object conditions);

    /** Reports, once per schema and construct and datafile revision, conditions the SDK cannot read, which fail their node closed. */
    void conditionsUnsupported(String schema, String construct);

    /** Reports, once per datafile revision, a limit with no value or one its keyword cannot use, which fails the field. */
    void readFailed(Keywords.Problem problem, String schema);

    /** Reports, at debug level each time, that a keyword was left out since what it reads has no value. */
    void readSkipped(String schema, String keyword, String read);

    final class Resolved {
        final Map<String, Object> node;
        final Validator validate;

        Resolved(Map<String, Object> node, Validator validate) {
            this.node = node;
            this.validate = validate;
        }
    }
}

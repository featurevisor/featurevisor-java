package com.featurevisor.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

public enum Operator {
    EQUALS("equals"),
    NOT_EQUALS("notEquals"),
    EXISTS("exists"),
    NOT_EXISTS("notExists"),
    IS_NULL("isNull"),
    NOT_NULL("notNull"),
    EMPTY("empty"),
    NOT_EMPTY("notEmpty"),

    // numeric
    GREATER_THAN("greaterThan"),
    GREATER_THAN_OR_EQUALS("greaterThanOrEquals"),
    LESS_THAN("lessThan"),
    LESS_THAN_OR_EQUALS("lessThanOrEquals"),

    // string
    CONTAINS("contains"),
    NOT_CONTAINS("notContains"),
    STARTS_WITH("startsWith"),
    ENDS_WITH("endsWith"),

    // semver (string)
    SEMVER_EQUALS("semverEquals"),
    SEMVER_NOT_EQUALS("semverNotEquals"),
    SEMVER_GREATER_THAN("semverGreaterThan"),
    SEMVER_GREATER_THAN_OR_EQUALS("semverGreaterThanOrEquals"),
    SEMVER_LESS_THAN("semverLessThan"),
    SEMVER_LESS_THAN_OR_EQUALS("semverLessThanOrEquals"),

    // date comparisons
    BEFORE("before"),
    AFTER("after"),

    // array of strings
    INCLUDES("includes"),
    NOT_INCLUDES("notIncludes"),
    INCLUDES_ANY("includesAny"),
    NOT_INCLUDES_ANY("notIncludesAny"),

    // regex
    MATCHES("matches"),
    NOT_MATCHES("notMatches"),

    // array of strings
    IN("in"),
    NOT_IN("notIn");

    private final String value;

    private static final java.util.Map<String, Operator> BY_VALUE = byValue();

    private static java.util.Map<String, Operator> byValue() {
        java.util.Map<String, Operator> byValue = new java.util.HashMap<>();
        for (Operator operator : values()) byValue.put(operator.value, operator);
        return java.util.Map.copyOf(byValue);
    }

    Operator(String value) {
        this.value = value;
    }

    /** The operator a datafile names, or null for one this SDK does not know. */
    static Operator lookup(String value) {
        // An immutable map refuses to look up null.
        return value == null ? null : BY_VALUE.get(value);
    }

    @JsonValue
    public String getValue() {
        return value;
    }

    @JsonCreator
    public static Operator fromValue(String value) {
        Operator operator = lookup(value);
        if (operator != null) return operator;
        throw new IllegalArgumentException("Unknown condition operator: " + value);
    }
}

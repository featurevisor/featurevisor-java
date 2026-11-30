package com.featurevisor.sdk;

import java.util.Objects;

/** The immediate evaluation requesting a prerequisite getter. */
public final class DependencyOf {
    private final String type;
    private final String featureKey;
    private final String variableKey;
    private final String key;

    public DependencyOf(String type, String featureKey, String variableKey) {
        this(type, featureKey, variableKey, null);
    }

    private DependencyOf(String type, String featureKey, String variableKey, String key) {
        this.type = type;
        this.featureKey = featureKey;
        this.variableKey = variableKey;
        this.key = key;
    }

    /** A package's entry asking, such as {@code ("schema", "signUp")}. */
    public static DependencyOf ofEntry(String type, String key) {
        return new DependencyOf(type, null, null, key);
    }

    static DependencyOf from(EvaluateOptions options) {
        return new DependencyOf(options.getType(), options.isGlobalVariable() ? null : options.getFeatureKey(), options.getVariableKey());
    }

    public String getType() { return type; }
    public String getFeatureKey() { return featureKey; }
    public String getVariableKey() { return variableKey; }
    /** A package entry's key, such as a schema's, or null for a feature or variable. */
    public String getKey() { return key; }

    @Override public boolean equals(Object other) {
        if (!(other instanceof DependencyOf)) return false;
        DependencyOf value = (DependencyOf) other;
        return Objects.equals(type, value.type)
            && Objects.equals(featureKey, value.featureKey)
            && Objects.equals(variableKey, value.variableKey)
            && Objects.equals(key, value.key);
    }

    @Override public int hashCode() { return Objects.hash(type, featureKey, variableKey, key); }
}

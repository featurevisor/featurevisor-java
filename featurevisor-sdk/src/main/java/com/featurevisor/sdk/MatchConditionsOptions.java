package com.featurevisor.sdk;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Options for {@link FeaturevisorModuleApi#matchConditions}: what is asking,
 * such as {@code type("schema").key("signUp")}, which feature and variable
 * leaves see as their {@code dependencyOf}, and readers for leaves only the
 * package knows, such as {@code input}.
 */
public final class MatchConditionsOptions {
    private String type;
    private String key;
    private Map<String, ConditionReader> readers;

    public MatchConditionsOptions type(String type) { this.type = type; return this; }
    public MatchConditionsOptions key(String key) { this.key = key; return this; }

    /** Answers leaves with this key, such as {@code input}, through the reader. */
    public MatchConditionsOptions reader(String name, ConditionReader reader) {
        if (readers == null) readers = new LinkedHashMap<>();
        readers.put(name, reader);
        return this;
    }

    public String getType() { return type; }
    public String getKey() { return key; }
    public Map<String, ConditionReader> getReaders() {
        return readers == null ? Collections.emptyMap() : Collections.unmodifiableMap(readers);
    }
}

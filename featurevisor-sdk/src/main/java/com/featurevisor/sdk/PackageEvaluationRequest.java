package com.featurevisor.sdk;

import java.util.Map;

/**
 * What {@link FeaturevisorModuleApi#evaluate} and {@link FeaturevisorModuleApi#read} evaluate:
 * a package's own type, such as {@code schema}, which modules see as the evaluation's type, the
 * entry's key, and a context merged over the instance's.
 */
public final class PackageEvaluationRequest {
    private final String type;
    private final String key;
    private Map<String, Object> context;

    public PackageEvaluationRequest(String type, String key) {
        this.type = type;
        this.key = key;
    }

    public PackageEvaluationRequest context(Map<String, Object> context) { this.context = context; return this; }

    public String getType() { return type; }
    public String getKey() { return key; }
    public Map<String, Object> getContext() { return context; }
}

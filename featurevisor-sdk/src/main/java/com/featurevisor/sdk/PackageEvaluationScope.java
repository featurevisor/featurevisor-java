package com.featurevisor.sdk;

import java.util.Collections;
import java.util.Map;

/** What a package evaluation's callback reads with. */
public interface PackageEvaluationScope {
    /** The context after every module's {@code beforeEvaluation}, as a getter's conditions see it. */
    Map<String, Object> getContext();

    /**
     * Answers conditions with that context, in the evaluation's one dependency
     * session, as {@link FeaturevisorModuleApi#matchConditions} does otherwise.
     * Readers answer leaves only the package knows, such as {@code input}.
     */
    boolean matchConditions(Object conditions, Map<String, ConditionReader> readers);

    default boolean matchConditions(Object conditions) {
        return matchConditions(conditions, Collections.emptyMap());
    }
}

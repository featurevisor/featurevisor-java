package com.featurevisor.sdk;

import java.util.Collections;
import java.util.Map;

/**
 * What a package evaluation's callback reads with. Its conditions answer in one dependency
 * session, which is not safe to share between threads, so use a scope only on the thread that
 * runs its callback. Separate package evaluations are safe from many threads.
 */
public interface PackageEvaluationScope {
    /** The context after every module's {@code beforeEvaluation}, as a getter's conditions see it. */
    Map<String, Object> getContext();

    /**
     * Answers conditions with that context, in the evaluation's one dependency
     * session, as {@link FeaturevisorModuleApi#matchConditions} does otherwise.
     * Readers answer leaves only the package knows, such as {@code input}. In
     * {@link FeaturevisorModuleApi#evaluate}, a condition that cannot be answered throws, and
     * so does every one after it. In {@link FeaturevisorModuleApi#read}, it does not match.
     */
    boolean matchConditions(Object conditions, Map<String, ConditionReader> readers);

    default boolean matchConditions(Object conditions) {
        return matchConditions(conditions, Collections.emptyMap());
    }
}

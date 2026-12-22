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

    /**
     * Reads what a condition's {@code valueFrom} reads, in the same session: {@code { attribute }}
     * from the context, {@code { variable, path }} for a global variable or
     * {@code { feature, variable, path }} for a feature's, with sticky values and modules, as a
     * dependency of the entry. {@link ConditionReader#ABSENT} when there is no value, which differs
     * from {@code null}, a value that is there. A read that cannot be answered, such as a
     * dependency cycle, fails the whole of {@link FeaturevisorModuleApi#evaluate}, and only
     * itself in {@link FeaturevisorModuleApi#read}, which reports it and answers no value.
     */
    default Object read(Map<String, Object> source) {
        throw new UnsupportedOperationException("This scope cannot read values");
    }
}

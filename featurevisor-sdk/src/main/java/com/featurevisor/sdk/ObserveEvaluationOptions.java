package com.featurevisor.sdk;

import java.util.Collections;
import java.util.Map;

/** What a module's {@code observeEvaluation} gets beside the evaluation. */
public final class ObserveEvaluationOptions {
    /** The application asked, through a getter, a child's or a package's method. */
    public static final String SOURCE_APPLICATION = "application";
    /** Another evaluation asked for it, through a condition, a composition or a package's conditions. */
    public static final String SOURCE_DEPENDENCY = "dependency";
    /** {@code getFeatureEvaluations} or {@code getVariableEvaluations} read it for their result. */
    public static final String SOURCE_BULK = "bulk";

    private final String source;
    private final Map<String, Object> context;

    /** Public so an application can test its own observer. */
    public ObserveEvaluationOptions(String source, Map<String, Object> context) {
        this.source = source;
        this.context = context;
    }

    /**
     * Where the evaluation came from: {@code application}, {@code dependency} or {@code bulk}.
     * A read a module or an observer makes during a bulk read is its own, {@code application}.
     */
    public String getSource() { return source; }

    /** The context it was evaluated with, after every module's {@code beforeEvaluation}, read only. */
    public Map<String, Object> getContext() {
        return context == null ? Collections.emptyMap() : Collections.unmodifiableMap(context);
    }
}

package com.featurevisor.schemas;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What a {@link Refinement.ParamsCheck} answers: that the value passes, or that it fails with params that join
 * the issue's and fill its message, such as the slug that is taken, never over {@code refine} or {@code title}.
 */
public final class CheckResult {
    private static final CheckResult PASS = new CheckResult(true, Collections.emptyMap());
    private static final CheckResult FAIL = new CheckResult(false, Collections.emptyMap());

    private final boolean passed;
    private final Map<String, Object> params;

    private CheckResult(boolean passed, Map<String, Object> params) {
        this.passed = passed;
        this.params = params;
    }

    public static CheckResult pass() {
        return PASS;
    }

    public static CheckResult fail() {
        return FAIL;
    }

    /** A failure whose params join the issue's and fill its message. */
    public static CheckResult fail(Map<String, ?> params) {
        return new CheckResult(false, Collections.unmodifiableMap(new LinkedHashMap<>(params)));
    }

    public boolean passed() { return passed; }

    public Map<String, Object> getParams() { return params; }
}

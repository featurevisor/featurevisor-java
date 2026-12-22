package com.featurevisor.schemas;

import com.featurevisor.sdk.ConditionReader;
import java.util.Map;

/** What a check in code gets besides the value at its path. */
public final class CheckInfo {
    private final Object input;
    private final Map<String, Object> context;

    CheckInfo(Object input, Map<String, Object> context) {
        this.input = input == ConditionReader.ABSENT ? null : input;
        this.context = context;
    }

    /**
     * The whole value being validated, as maps, lists and primitives. For a
     * search or a lookup outside validation, the values {@code withInput} gave,
     * or null without them.
     */
    public Object getInput() { return input; }

    /** The context validation uses: the instance's, with any given to the call merged over it. */
    public Map<String, Object> getContext() { return context; }

    /** The value at a path in the input, such as {@code password} or {@code items.0.name}, or null. */
    public Object read(String path) {
        Object current = input;
        for (Paths.Step step : Paths.parse(path)) {
            if (step.kind == Paths.Kind.KEY && current instanceof Map) current = ((Map<?, ?>) current).get(step.key);
            else if (step.kind == Paths.Kind.INDEX && current instanceof java.util.List
                && step.index < ((java.util.List<?>) current).size()) current = ((java.util.List<?>) current).get(step.index);
            else return null;
        }
        return current;
    }
}

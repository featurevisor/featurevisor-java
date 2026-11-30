package com.featurevisor.sdk;

/**
 * Reads the value a kind of condition leaf only a package knows refers to,
 * such as {@code { "input": "country", "operator": "equals", "value": "nl" }},
 * which a schemas package answers from the value it validates.
 */
@FunctionalInterface
public interface ConditionReader {
    /** What a reader returns when nothing is at the path, which differs from a JSON {@code null}. */
    Object ABSENT = new Object() {
        @Override public String toString() { return "ABSENT"; }
    };

    /**
     * The value at a leaf's path, such as {@code country} or {@code items.0.room},
     * or {@link #ABSENT} when there is none.
     */
    Object read(String path);
}

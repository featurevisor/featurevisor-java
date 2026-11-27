package com.featurevisor.schemas;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletionStage;

/**
 * A check in code that rules cannot express, such as whether a username is
 * taken: it gets the value at its path and passes with {@code true}. It runs
 * after the rules, and only where they found no issue at or inside its path,
 * nor in a field it {@link #reads}.
 *
 * <pre>{@code
 * Refinement.of("passwordsMatch", "confirm", (value, info) -> value.equals(info.read("password")))
 *     .reads("password")
 *     .message("Passwords must match")
 * }</pre>
 */
public final class Refinement {
    /** A check that answers at once. */
    @FunctionalInterface
    public interface Check {
        boolean test(Object value, CheckInfo info);
    }

    /** A check that answers later, such as one asking a server. */
    @FunctionalInterface
    public interface AsyncCheck {
        CompletionStage<Boolean> test(Object value, CheckInfo info);
    }

    private final String key;
    private final String path;
    private final List<String> reads;
    private final String message;
    private final Check check;
    private final AsyncCheck asyncCheck;

    private Refinement(String key, String path, List<String> reads, String message, Check check, AsyncCheck asyncCheck) {
        this.key = key;
        this.path = path == null ? "" : path;
        this.reads = reads;
        this.message = message;
        this.check = check;
        this.asyncCheck = asyncCheck;
    }

    /** A check of the whole value. */
    public static Refinement of(String key, Check check) {
        return of(key, "", check);
    }

    /** A check of the value at a path, such as {@code confirm}, {@code items[].name} or {@code labels.*}. */
    public static Refinement of(String key, String path, Check check) {
        return new Refinement(key, path, Collections.emptyList(), null, check, null);
    }

    public static Refinement async(String key, AsyncCheck check) {
        return async(key, "", check);
    }

    public static Refinement async(String key, String path, AsyncCheck check) {
        return new Refinement(key, path, Collections.emptyList(), null, null, check);
    }

    /** The fields besides its own it reads, so their issues hold it back. */
    public Refinement reads(String... paths) {
        return new Refinement(key, path, Collections.unmodifiableList(Arrays.asList(paths)), message, check, asyncCheck);
    }

    /** Its message, a template that schema messages for its key can replace. */
    public Refinement message(String message) {
        return new Refinement(key, path, reads, message, check, asyncCheck);
    }

    public String getKey() { return key; }
    public String getPath() { return path; }
    public List<String> getReads() { return reads; }
    public String getMessage() { return message; }
    public boolean isAsync() { return asyncCheck != null; }

    /** Its answer: a Boolean, or a stage that completes with one. */
    Object run(Object value, CheckInfo info) {
        return asyncCheck != null ? asyncCheck.test(value, info) : (Object) check.test(value, info);
    }
}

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

    /** A check that answers at once, passing or failing with params for its message. */
    @FunctionalInterface
    public interface ParamsCheck {
        CheckResult test(Object value, CheckInfo info);
    }

    /** A check that answers later, passing or failing with params for its message. */
    @FunctionalInterface
    public interface AsyncParamsCheck {
        CompletionStage<CheckResult> test(Object value, CheckInfo info);
    }

    private final String key;
    private final String path;
    private final List<String> reads;
    private final String message;
    private final Check check;
    private final AsyncCheck asyncCheck;
    private final ParamsCheck paramsCheck;
    private final AsyncParamsCheck asyncParamsCheck;

    private Refinement(String key, String path, List<String> reads, String message, Check check, AsyncCheck asyncCheck,
            ParamsCheck paramsCheck, AsyncParamsCheck asyncParamsCheck) {
        this.paramsCheck = paramsCheck;
        this.asyncParamsCheck = asyncParamsCheck;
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
        return new Refinement(key, path, Collections.emptyList(), null, check, null, null, null);
    }

    /** A check of the whole value that answers later. */
    public static Refinement async(String key, AsyncCheck check) {
        return async(key, "", check);
    }

    /** A check of the value at a path that answers later. */
    public static Refinement async(String key, String path, AsyncCheck check) {
        return new Refinement(key, path, Collections.emptyList(), null, null, check, null, null);
    }

    /** A check of the value at a path that fails with params, which join its issue's and fill its message. */
    public static Refinement withParams(String key, String path, ParamsCheck check) {
        return new Refinement(key, path, Collections.emptyList(), null, null, null, check, null);
    }

    /** As {@link #withParams}, for a check that answers later. */
    public static Refinement asyncWithParams(String key, String path, AsyncParamsCheck check) {
        return new Refinement(key, path, Collections.emptyList(), null, null, null, null, check);
    }

    /** The fields besides its own it reads, so their issues hold it back. */
    public Refinement reads(String... paths) {
        return new Refinement(key, path, Collections.unmodifiableList(Arrays.asList(paths)), message, check, asyncCheck, paramsCheck, asyncParamsCheck);
    }

    /** Its message, a template that schema messages for its key can replace. */
    public Refinement message(String message) {
        return new Refinement(key, path, reads, message, check, asyncCheck, paramsCheck, asyncParamsCheck);
    }

    /** Names the check in its issue's {@code refine} param. */
    public String getKey() { return key; }
    /** The path it checks, empty for the whole value. */
    public String getPath() { return path; }
    /** The other fields it reads. */
    public List<String> getReads() { return reads; }
    /** Its message template, or null. */
    public String getMessage() { return message; }
    /** Whether it answers later. */
    public boolean isAsync() { return asyncCheck != null || asyncParamsCheck != null; }

    /** Its answer: a Boolean or a {@link CheckResult}, or a stage that completes with one. */
    Object run(Object value, CheckInfo info) {
        if (asyncCheck != null) return asyncCheck.test(value, info);
        if (asyncParamsCheck != null) return asyncParamsCheck.test(value, info);
        if (paramsCheck != null) return paramsCheck.test(value, info);
        return (Object) check.test(value, info);
    }
}

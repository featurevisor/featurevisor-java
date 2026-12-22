package com.featurevisor.schemas;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletionStage;

/**
 * Choices for a field that come from the application, such as cities from a
 * service: {@code search} suggests them as a person types, and {@code lookup}
 * checks a value when validating, which fails with {@code enum} when it finds
 * nothing.
 *
 * <pre>{@code
 * OptionSource.of("cities", "city")
 *     .search((query, info) -> cities.search(query))
 *     .lookup((value, info) -> cities.find((String) value))
 * }</pre>
 */
public final class OptionSource {
    /** Suggestions for a query: values, or maps with a {@code value} and what to show, such as a {@code title}. */
    @FunctionalInterface
    public interface Search {
        List<?> search(String query, CheckInfo info);
    }

    /** As {@link Search}, answering later. */
    @FunctionalInterface
    public interface AsyncSearch {
        CompletionStage<? extends List<?>> search(String query, CheckInfo info);
    }

    /**
     * The choice for a value, or null, or false, when there is none. A map is
     * what the source says about it, such as its {@code title}.
     */
    @FunctionalInterface
    public interface Lookup {
        Object lookup(Object value, CheckInfo info);
    }

    /** As {@link Lookup}, answering later. */
    @FunctionalInterface
    public interface AsyncLookup {
        CompletionStage<?> lookup(Object value, CheckInfo info);
    }

    private final String key;
    private final String path;
    private final List<String> reads;
    private final String message;
    private final Search search;
    private final AsyncSearch asyncSearch;
    private final Lookup lookup;
    private final AsyncLookup asyncLookup;

    private OptionSource(String key, String path, List<String> reads, String message,
            Search search, AsyncSearch asyncSearch, Lookup lookup, AsyncLookup asyncLookup) {
        this.key = key;
        this.path = path == null ? "" : path;
        this.reads = reads;
        this.message = message;
        this.search = search;
        this.asyncSearch = asyncSearch;
        this.lookup = lookup;
        this.asyncLookup = asyncLookup;
    }

    /** A source for the field at a path, such as {@code city}, or {@code tags[]} for a list's items. */
    public static OptionSource of(String key, String path) {
        return new OptionSource(key, path, Collections.emptyList(), null, null, null, null, null);
    }

    /** A copy that suggests choices with this. */
    public OptionSource search(Search search) {
        return new OptionSource(key, path, reads, message, search, null, lookup, asyncLookup);
    }

    /** A copy that suggests choices with this, answering later. */
    public OptionSource searchAsync(AsyncSearch search) {
        return new OptionSource(key, path, reads, message, null, search, lookup, asyncLookup);
    }

    /** A copy that checks a value with this. */
    public OptionSource lookup(Lookup lookup) {
        return new OptionSource(key, path, reads, message, search, asyncSearch, lookup, null);
    }

    /** A copy that checks a value with this, answering later. */
    public OptionSource lookupAsync(AsyncLookup lookup) {
        return new OptionSource(key, path, reads, message, search, asyncSearch, null, lookup);
    }

    /** The fields besides its own it reads, such as a country for cities. */
    public OptionSource reads(String... paths) {
        return new OptionSource(key, path, Collections.unmodifiableList(Arrays.asList(paths)), message,
            search, asyncSearch, lookup, asyncLookup);
    }

    /** The message when a lookup finds nothing. */
    public OptionSource message(String message) {
        return new OptionSource(key, path, reads, message, search, asyncSearch, lookup, asyncLookup);
    }

    /** Names the source in its issue's {@code optionSource} param. */
    public String getKey() { return key; }
    /** The path of its field. */
    public String getPath() { return path; }
    /** The other fields it reads. */
    public List<String> getReads() { return reads; }
    /** The message when a lookup finds nothing, or null. */
    public String getMessage() { return message; }
    /** Whether it suggests choices. */
    public boolean canSearch() { return search != null || asyncSearch != null; }
    /** Whether it checks values. */
    public boolean canLookup() { return lookup != null || asyncLookup != null; }

    Object runSearch(String query, CheckInfo info) {
        return asyncSearch != null ? asyncSearch.search(query, info) : search.search(query, info);
    }

    Object runLookup(Object value, CheckInfo info) {
        return asyncLookup != null ? asyncLookup.lookup(value, info) : lookup.lookup(value, info);
    }
}

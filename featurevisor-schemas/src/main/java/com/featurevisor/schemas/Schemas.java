package com.featurevisor.schemas;

import com.fasterxml.jackson.core.type.TypeReference;
import com.featurevisor.sdk.Featurevisor;
import com.featurevisor.sdk.FeaturevisorEventName;
import com.featurevisor.sdk.FeaturevisorUnsubscribe;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Validates data against the schemas a Featurevisor instance's datafile
 * carries. It holds no copy of them: every handle reads the current datafile
 * when it is used, so a new datafile takes effect at the next validation.
 *
 * <pre>{@code
 * Schemas schemas = Schemas.create(f);
 * SchemaResult result = schemas.validate("signUp", request);
 * if (!result.isValid()) return badRequest(result.getFlattened());
 * }</pre>
 */
public final class Schemas implements AutoCloseable {
    /** The first featurevisor-java release whose modules answer package evaluations and read values, which this package needs. */
    static final String FIRST_RELEASE = "5.4.0";

    private final Store store;
    private final SchemaHandle.Context context;
    private final Map<String, SchemaHandle> handles = new ConcurrentHashMap<>();
    /** The handles made with options, held weakly by the options object, so those no longer used take theirs along. */
    private final Map<HandleOptions, Map<String, SchemaHandle>> withOptions = new WeakHashMap<>();
    private final Set<FeaturevisorUnsubscribe> listeners = ConcurrentHashMap.newKeySet();

    private Schemas(Featurevisor f, SchemasOptions options) {
        this.store = new Store(f);
        this.context = new SchemaHandle.Context(store, options == null ? new SchemasOptions() : options, this);
    }

    /** Schemas for the instance {@code Featurevisor.createFeaturevisor} returns. Pass a child's context to validate instead of a child. */
    public static Schemas create(Featurevisor f) {
        return new Schemas(f, null);
    }

    /** As {@link #create(Featurevisor)}, with messages and a translator for every schema. */
    public static Schemas create(Featurevisor f, SchemasOptions options) {
        return new Schemas(f, options);
    }

    /** A schema's handle, the same one for the same key. A key the datafile lacks keeps no handle. */
    public SchemaHandle get(String key) {
        SchemaHandle handle = handles.get(key);
        if (handle == null) {
            handle = new SchemaHandle(context, key, null);
            // Only for a key the datafile has, so asking for keys it lacks keeps nothing.
            if (store.entry(key) != null) {
                SchemaHandle existing = handles.putIfAbsent(key, handle);
                if (existing != null) handle = existing;
            }
        }
        return handle;
    }

    /**
     * A schema's handle with a form's messages, refinements and option sources, the same one for the
     * same options object, compared by identity. The handles are kept with the options object, so they
     * go when it does.
     */
    public SchemaHandle get(String key, HandleOptions options) {
        if (options == null) return get(key);
        synchronized (withOptions) {
            Map<String, SchemaHandle> byKey = withOptions.get(options);
            SchemaHandle handle = byKey == null ? null : byKey.get(key);
            if (handle != null) return handle;
            handle = new SchemaHandle(context, key, options.form());
            // Only for a key the datafile has, as without options.
            if (store.entry(key) != null) withOptions.computeIfAbsent(options, each -> new HashMap<>()).put(key, handle);
            return handle;
        }
    }

    /** The value that was checked, or its issues. */
    public SchemaResult validate(String key, Object value) {
        return get(key).validate(value);
    }

    /** As {@link #validate(String, Object)}, with a context merged over the instance's. */
    public SchemaResult validate(String key, Object value, Map<String, Object> context) {
        return get(key).validate(value, context);
    }

    /** Whether a value passes. */
    public boolean isValid(String key, Object value) {
        return get(key).isValid(value);
    }

    /** Whether a value passes, with a context. */
    public boolean isValid(String key, Object value, Map<String, Object> context) {
        return get(key).isValid(value, context);
    }

    /** The value, or a {@link SchemaException} with the issues found. */
    public Object parse(String key, Object value) {
        return get(key).parse(value);
    }

    /** The value that was checked, or a {@link SchemaException}, with a context. */
    public Object parse(String key, Object value, Map<String, Object> context) {
        return get(key).parse(value, context);
    }

    /** As {@link #isValid(String, Object)}, without waiting for checks. */
    public CompletableFuture<Boolean> isValidAsync(String key, Object value) {
        return get(key).isValidAsync(value);
    }

    /** Whether a value passes, with a context, without waiting for checks. */
    public CompletableFuture<Boolean> isValidAsync(String key, Object value, Map<String, Object> context) {
        return get(key).isValidAsync(value, context);
    }

    /** The value that was checked, later, failing with a {@link SchemaException}. */
    public CompletableFuture<Object> parseAsync(String key, Object value) {
        return get(key).parseAsync(value);
    }

    /** As {@link #parseAsync(String, Object)}, with a context. */
    public CompletableFuture<Object> parseAsync(String key, Object value, Map<String, Object> context) {
        return get(key).parseAsync(value, context);
    }

    /** The value as the rules read it, converted to a type, or a {@link SchemaException}. */
    public <T> T parse(String key, Object value, Class<T> type) {
        return get(key).parse(value, type);
    }

    /** What was checked, converted to a class, with a context. */
    public <T> T parse(String key, Object value, Map<String, Object> context, Class<T> type) {
        return get(key).parse(value, context, type);
    }

    /** What was checked, converted to a generic type. */
    public <T> T parse(String key, Object value, TypeReference<T> type) {
        return get(key).parse(value, type);
    }

    /** What was checked, converted to a generic type, with a context. */
    public <T> T parse(String key, Object value, Map<String, Object> context, TypeReference<T> type) {
        return get(key).parse(value, context, type);
    }

    /**
     * Issues in the order a person reads the form, for an error summary or for focusing the first field
     * with an issue: issues about the whole value first, then by the handle's fields in their order, depth
     * first, rows by index, with a key the schema does not describe after those it does. Give it the
     * handle {@code withInput} makes for the value, when mutations or a choice bring some of the fields.
     * Issues at one place keep the order they came in. Validation itself promises no order, since each
     * platform walks a value in its own.
     */
    public static List<SchemaIssue> orderIssues(List<SchemaIssue> issues, SchemaHandle handle) {
        return FlattenedIssues.order(issues, handle);
    }

    /**
     * Any list of issues by field, for an error response: a result's and an application's own, as
     * {@link SchemaIssue#of} makes them, after {@link #orderIssues}.
     */
    public static FlattenedIssues flattenIssues(List<? extends SchemaIssue> issues) {
        return FlattenedIssues.of(issues);
    }

    /** The keys of the schemas the datafile carries. */
    public List<String> getKeys() {
        return store.keys();
    }

    /** Whether the datafile carries a schema. */
    public boolean has(String key) {
        return store.entry(key) != null;
    }

    /**
     * Calls back on every datafile the SDK instance accepts, and every change of its context or sticky values,
     * until closed.
     */
    FeaturevisorUnsubscribe listen(Runnable callback) {
        FeaturevisorUnsubscribe[] stop = new FeaturevisorUnsubscribe[1];
        List<FeaturevisorUnsubscribe> subscriptions = new java.util.ArrayList<>();
        for (FeaturevisorEventName event : new FeaturevisorEventName[] {
            FeaturevisorEventName.DATAFILE_SET, FeaturevisorEventName.CONTEXT_SET,
            FeaturevisorEventName.STICKY_FEATURES_SET, FeaturevisorEventName.STICKY_VARIABLES_SET }) {
            subscriptions.add(store.f.on(event, details -> callback.run()));
        }
        stop[0] = () -> {
            listeners.remove(stop[0]);
            for (FeaturevisorUnsubscribe each : subscriptions) each.unsubscribe();
        };
        listeners.add(stop[0]);
        return stop[0];
    }

    /** Stops every subscription and removes the module from the SDK instance. */
    @Override
    public void close() {
        for (FeaturevisorUnsubscribe stop : listeners.toArray(new FeaturevisorUnsubscribe[0])) stop.unsubscribe();
        listeners.clear();
        store.close();
    }
}

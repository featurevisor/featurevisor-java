package com.featurevisor.schemas;

import com.featurevisor.sdk.ConditionReader;
import com.featurevisor.sdk.Evaluation;
import com.featurevisor.sdk.Featurevisor;
import com.featurevisor.sdk.FeaturevisorDiagnostic;
import com.featurevisor.sdk.FeaturevisorEventName;
import com.featurevisor.sdk.FeaturevisorLogLevel;
import com.featurevisor.sdk.FeaturevisorModule;
import com.featurevisor.sdk.FeaturevisorModuleApi;
import com.featurevisor.sdk.FeaturevisorUnsubscribe;
import com.featurevisor.sdk.PackageAnswer;
import com.featurevisor.sdk.PackageEvaluationRequest;
import com.featurevisor.sdk.PackageEvaluationScope;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * What a {@link Schemas} instance reads through its SDK instance: the module
 * API, and schemas compiled by the entry the datafile holds, so a datafile that
 * changes one compiles it again and references resolve at call time.
 */
final class Store implements Resolver {
    static final String SECTION = "schemas";

    final Featurevisor f;
    final FeaturevisorModuleApi api;
    private final Runnable removeModule;
    private FeaturevisorUnsubscribe stopListening;

    /** A key that compares by identity, for caches of the datafile's own nodes. */
    static final class Identity {
        final Object value;

        Identity(Object value) { this.value = value; }

        @Override public boolean equals(Object other) { return other instanceof Identity && ((Identity) other).value == value; }
        @Override public int hashCode() { return System.identityHashCode(value); }
    }

    private final Generations<Map<String, Map<String, Object>>> mutated = new Generations<>();
    private final Generations<Validator> nodes = new Generations<>();
    /** What was reported for the datafile of {@code reportedRevision}, dropped when the revision changes. */
    private final Set<String> reported = new java.util.HashSet<>();
    private String reportedRevision;
    private boolean reportedAny;
    /** How many times the SDK instance's context or sticky values have changed, counted from the first view. */
    private final java.util.concurrent.atomic.AtomicLong contextChanges = new java.util.concurrent.atomic.AtomicLong();
    private final List<FeaturevisorUnsubscribe> contextListeners = new ArrayList<>();
    private boolean watching;

    /**
     * A cache keyed by the datafile's own nodes, in two generations. A datafile change starts a new
     * one, and a lookup that misses it moves a hit from the one before, so a node the new datafile
     * keeps stays cached, and one unused for two changes goes. Memory holds two datafiles' worth.
     */
    static final class Generations<V> {
        private volatile Map<Identity, V> current = new ConcurrentHashMap<>();
        private volatile Map<Identity, V> previous = new ConcurrentHashMap<>();

        V get(Identity key) {
            V found = current.get(key);
            if (found != null) return found;
            found = previous.get(key);
            if (found == null) return null;
            V existing = current.putIfAbsent(key, found);
            return existing != null ? existing : found;
        }

        V putIfAbsent(Identity key, V value) {
            V existing = current.putIfAbsent(key, value);
            return existing != null ? existing : value;
        }

        void next() {
            previous = current;
            current = new ConcurrentHashMap<>();
        }
    }

    /** SDK instances whose schemas module holds the package's name, which only one module on an instance can. */
    private static final Map<Featurevisor, Boolean> NAMED = Collections.synchronizedMap(new WeakHashMap<>());
    private static final String NAME = "@featurevisor/schemas";

    private final boolean named;

    Store(Featurevisor f) {
        if (f == null) throw new IllegalArgumentException("Schemas need a Featurevisor instance");
        this.f = f;
        AtomicReference<FeaturevisorModuleApi> captured = new AtomicReference<>();
        boolean takesName = NAMED.putIfAbsent(f, Boolean.TRUE) == null;
        // A module without evaluation hooks costs evaluations nothing.
        Runnable remove = f.addModule(new FeaturevisorModule(takesName ? NAME : null).setup(captured::set));
        if (remove == null && takesName) {
            // A module of the same name was added by hand.
            NAMED.remove(f);
            takesName = false;
            remove = f.addModule(new FeaturevisorModule(null).setup(captured::set));
        }
        this.named = takesName;
        this.removeModule = remove != null ? remove : () -> {};
        FeaturevisorModuleApi moduleApi = captured.get();
        if (moduleApi == null || !readsSections(moduleApi)) {
            close(false);
            throw new IllegalStateException(
                "featurevisor-schemas needs a featurevisor-java whose modules can read datafile sections, "
                    + Schemas.FIRST_RELEASE + " or later.");
        }
        // Validations answer through every module phase since the evaluation contract, which
        // renamed the earlier evaluate to read, so an SDK from before has no read.
        if (!answers()) {
            close(false);
            throw new IllegalStateException(
                "featurevisor-schemas needs a featurevisor-java whose modules answer package evaluations, "
                    + "the release published with it or later.");
        }
        this.api = moduleApi;
        // Caches keyed by the datafile's nodes keep what a datafile leaves alone, for two datafiles at most.
        this.stopListening = f.on(FeaturevisorEventName.DATAFILE_SET, details -> {
            mutated.next();
            nodes.next();
        });
    }

    /** Whether the SDK has the module API's {@code read} beside the answering {@code evaluate}. */
    private static boolean answers() {
        try {
            FeaturevisorModuleApi.class.getMethod("read", PackageEvaluationRequest.class, Function.class);
            return true;
        } catch (NoSuchMethodException old) {
            return false;
        }
    }

    private static boolean readsSections(FeaturevisorModuleApi api) {
        try {
            api.getEntryKeys(SECTION);
            return true;
        } catch (UnsupportedOperationException old) {
            return false;
        }
    }

    void close() {
        close(true);
    }

    private void close(boolean listening) {
        if (listening) stopListening.unsubscribe();
        synchronized (contextListeners) {
            for (FeaturevisorUnsubscribe stop : contextListeners) stop.unsubscribe();
            contextListeners.clear();
        }
        removeModule.run();
        if (named) NAMED.remove(f);
    }

    /** The entry as the datafile holds it, or null. */
    Map<String, Object> entry(String key) {
        return Json.map(api.getEntry(SECTION, key));
    }

    List<String> keys() {
        return Collections.unmodifiableList(new ArrayList<>(api.getEntryKeys(SECTION)));
    }

    /** What changes when the schema does, through the schemas it references too, since its hash covers them. */
    Object version(String key) {
        Map<String, Object> node = entry(key);
        if (node == null) return null;
        Object hash = node.get("hash");
        return hash != null ? hash : node;
    }

    @Override
    public Map<String, Object> node(String key) {
        return entry(key);
    }

    /**
     * The schema's node and validator, compiled once per entry. Compiling reads only the nodes
     * of the schemas it references, so a schema that references itself compiles.
     */
    @Override
    public Resolved resolve(String key) {
        Map<String, Object> node = entry(key);
        return node == null ? null : new Resolved(node, compile(node));
    }

    /**
     * A node's validator, kept per node and shared by every handle, since a datafile's entries
     * and a view's nodes are the same object for the same mutations.
     */
    Validator compile(Object node) {
        if (!(node instanceof Map)) return Engine.compileNode(node, this);
        Identity key = new Identity(node);
        Validator validate = nodes.get(key);
        return validate != null ? validate : nodes.putIfAbsent(key, Engine.compileNode(node, this));
    }

    /**
     * What a schema's package evaluation gives: its context, and a matcher for its conditions,
     * with {@code input} leaves reading the value at the node.
     */
    static final class Scope implements Matcher {
        final Map<String, Object> context;
        private final PackageEvaluationScope evaluation;
        /** Set once a condition failed the schema's evaluation, after which nothing it answers counts. */
        boolean failed;

        Scope(Map<String, Object> context, PackageEvaluationScope evaluation) {
            this.context = context;
            this.evaluation = evaluation;
        }

        @Override
        public boolean match(Object conditions, ConditionReader input) {
            if (evaluation == null) return false;
            try {
                return evaluation.matchConditions(conditions, Map.of("input", input));
            } catch (RuntimeException failure) {
                // Only an answering evaluation throws, and then every condition after it does too.
                failed = true;
                throw failure;
            }
        }
    }

    /**
     * Runs the callback in a read of the schema, so modules' {@code beforeEvaluation} sees it as
     * it sees a getter, and its conditions read the context they leave. Conditions read through
     * the SDK, so a segment means in a schema what it means in a flag. Nothing is observed, for
     * what answers nothing on its own, such as a field's description.
     */
    <T> T read(String key, Map<String, Object> context, Function<Scope, T> callback) {
        return api.read(new PackageEvaluationRequest("schema", key).context(context), scope ->
            callback.apply(new Scope(scope.getContext(), scope)));
    }

    /**
     * Runs the callback in the schema's evaluation, through every module phase, as {@link #read}
     * does and then {@code afterEvaluation} and {@code observeEvaluation}, so modules see the
     * validation. The callback answers the reason and details. A condition that fails, such as
     * one reading a dependency cycle, makes the answer {@code error}, while an error of the
     * application's own that the callback throws, such as a translator's, is thrown again once
     * modules have seen the evaluation fail, unless a condition had failed first.
     */
    Evaluation evaluate(String key, Map<String, Object> context, Function<Scope, PackageAnswer> callback) {
        Answering answering = new Answering(callback);
        Evaluation evaluation = api.evaluate(new PackageEvaluationRequest("schema", key).context(context), answering);
        if (answering.thrown instanceof RuntimeException) throw (RuntimeException) answering.thrown;
        if (answering.thrown instanceof Error) throw (Error) answering.thrown;
        return evaluation;
    }

    /** A schema evaluation's callback, which keeps an error of the application's own to throw again. */
    private static final class Answering implements Function<PackageEvaluationScope, PackageAnswer> {
        private final Function<Scope, PackageAnswer> callback;
        Throwable thrown;

        Answering(Function<Scope, PackageAnswer> callback) {
            this.callback = callback;
        }

        @Override
        public PackageAnswer apply(PackageEvaluationScope scope) {
            Scope schema = new Scope(scope.getContext(), scope);
            try {
                return callback.apply(schema);
            } catch (RuntimeException | Error error) {
                if (!schema.failed) thrown = error;
                throw error;
            }
        }
    }

    @Override
    public Map<String, Object> mutated(Map<String, Object> node, String id, Supplier<Map<String, Object>> make) {
        Identity key = new Identity(node);
        Map<String, Map<String, Object>> byId = mutated.get(key);
        if (byId == null) byId = mutated.putIfAbsent(key, new ConcurrentHashMap<>());
        Map<String, Object> rules = byId.get(id);
        if (rules == null) {
            rules = make.get();
            Map<String, Object> existing = byId.putIfAbsent(id, rules);
            if (existing != null) rules = existing;
        }
        return rules;
    }

    /**
     * A number that changes when the SDK instance's context or sticky values do, which a view's
     * conditions read. It listens from its first call on, so an instance without a view never
     * makes the SDK work out what changed.
     */
    long contextVersion() {
        synchronized (contextListeners) {
            if (!watching) {
                watching = true;
                for (FeaturevisorEventName event : new FeaturevisorEventName[] {
                    FeaturevisorEventName.CONTEXT_SET, FeaturevisorEventName.STICKY_FEATURES_SET,
                    FeaturevisorEventName.STICKY_VARIABLES_SET }) {
                    contextListeners.add(f.on(event, details -> contextChanges.incrementAndGet()));
                }
            }
        }
        return contextChanges.get();
    }

    /** Reports a diagnostic once per id and datafile revision. */
    private void once(String id, FeaturevisorDiagnostic diagnostic) {
        synchronized (reported) {
            String revision = api.getRevision();
            if (!reportedAny || !java.util.Objects.equals(revision, reportedRevision)) {
                reportedAny = true;
                reportedRevision = revision;
                reported.clear();
            }
            if (!reported.add(id)) return;
        }
        api.reportDiagnostic(diagnostic);
    }

    @Override
    public void unsupportedPattern(String pattern) {
        once("pattern\0" + pattern, new FeaturevisorDiagnostic()
            .level(FeaturevisorLogLevel.ERROR)
            .code("schema_pattern_unsupported")
            .message("Pattern " + Json.stringify(pattern) + " does not compile in Java, so it fails every value.")
            .details(Map.of("pattern", pattern)));
    }

    @Override
    public void mutationFailed(String schema, RuntimeException error) {
        once("mutation\0" + schema, new FeaturevisorDiagnostic()
            .level(FeaturevisorLogLevel.ERROR)
            .code("schema_mutation_error")
            .message("A mutation of schema " + Json.stringify(schema) + " cannot be applied, so the rules it changes"
                + " fail every value.")
            .details(Map.of("schemaKey", schema))
            .originalError(error));
    }

    @Override
    public void referenceTooDeep(String schema) {
        once("depth\0" + schema, new FeaturevisorDiagnostic()
            .level(FeaturevisorLogLevel.ERROR)
            .code("schema_reference_depth")
            .message("Schema " + Json.stringify(schema) + " fails the value closed, since the value is nested more than "
                + Engine.MAX_REFERENCE_DEPTH + " references deep.")
            .details(Map.of("schemaKey", schema)));
    }

    @Override
    public void checkFailed(String schema, String check, String path, Throwable error) {
        Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("schemaKey", schema);
        details.put("check", check);
        details.put("path", path == null ? "" : path);
        once("check\0" + schema + "\0" + check, new FeaturevisorDiagnostic()
            .level(FeaturevisorLogLevel.ERROR)
            .code("schema_check_error")
            .message("Check " + Json.stringify(check) + " of schema " + Json.stringify(schema)
                + " threw or rejected, so the value it checks fails closed.")
            .details(details)
            .originalError(error));
    }

    /** Reports {@code schema_not_found} once per key and datafile revision. */
    void reportMissing(String key) {
        once("missing\0" + key, new FeaturevisorDiagnostic()
            .level(FeaturevisorLogLevel.WARN)
            .code("schema_not_found")
            .message("Schema \"" + key + "\" is not in the datafile. Check that a target delivers it.")
            .details(Map.of("schemaKey", key)));
    }

    /** A field inside a schema: its node, and the message path and messages around it. */
    static final class Location {
        final Object node;
        final List<String> mpath;
        /** Schema messages of the nodes on the way, not the field's own, which validating it adds. */
        final List<Messages.Scope> scopes;
        /** The field's value in a view's values. */
        final Object value;
        /** Whether the object the field sits in requires it, after that object's mutations in a view. */
        final boolean required;

        Location(Object node, List<String> mpath, List<Messages.Scope> scopes, Object value, boolean required) {
            this.node = node;
            this.mpath = mpath;
            this.scopes = scopes;
            this.value = value;
            this.required = required;
        }
    }

    /** The node of every item of an array without {@code items}, one object so a cache keyed by node hits. */
    private static final Map<String, Object> STRING_ITEMS = Map.of("type", "string");

    /** How a view walks: its values, from which step they apply, and what applies a node's matching mutations. */
    static final class Walk {
        final Object value;
        final int from;
        final BiFunction<Object, Object, Object> adjust;

        Walk(Object value, int from, BiFunction<Object, Object, Object> adjust) {
            this.value = value;
            this.from = from;
            this.adjust = adjust;
        }
    }

    /**
     * Follows a path from a node, through references, {@code properties}, array
     * items and the values an open object allows. It stops at {@code oneOf}, and
     * gives null for a path the schema does not describe. In a view, each node on
     * the way, and each schema it references, has its matching mutations applied
     * for the value there.
     */
    static Location locate(Resolver resolve, Object root, List<Paths.Step> steps, List<String> startMpath,
            List<Messages.Scope> startScopes, Walk walk) {
        Object node = root;
        Object value = walk != null ? walk.value : null;
        boolean required = false;
        List<String> mpath = new ArrayList<>(startMpath);
        List<Messages.Scope> scopes = new ArrayList<>(startScopes);

        for (int index = 0; index < steps.size(); index++) {
            Paths.Step step = steps.get(index);
            boolean inView = walk != null && index >= walk.from;
            BiFunction<Object, Object, Object> adjust = inView ? walk.adjust : null;
            // The node's messages, then those of each schema it references, at the same depth.
            List<String> seen = new ArrayList<>();
            Object resolved = adjust != null ? adjust.apply(node, value) : node;
            Map<String, Object> current;
            while (true) {
                current = Json.map(resolved);
                if (current == null) return null;
                Map<String, Object> messages = Json.map(current.get("messages"));
                if (messages != null) scopes.add(new Messages.Scope(messages, mpath.size()));
                String key = Json.string(current.get("schema"));
                if (key == null) break;
                if (seen.contains(key)) return null;
                seen.add(key);
                Object targetNode = resolve.node(key);
                resolved = adjust != null ? adjust.apply(targetNode, value) : targetNode;
            }
            if (current.get("oneOf") instanceof List) return null;
            required = false;

            if (step.kind == Paths.Kind.KEY) {
                Map<String, Object> properties = Json.map(current.get("properties"));
                // A key `required` lists is required whatever `properties` holds.
                required = current.get("required") instanceof List && ((List<?>) current.get("required")).contains(step.key);
                if (properties != null && properties.containsKey(step.key)) {
                    node = properties.get(step.key);
                    mpath.add(step.key);
                } else if (current.get("additionalProperties") instanceof Map) {
                    node = current.get("additionalProperties");
                    mpath.add("*");
                } else {
                    return null;
                }
                if (inView) value = Json.get(value, step.key);
                continue;
            }

            if (step.kind == Paths.Kind.VALUES) {
                if (!(current.get("additionalProperties") instanceof Map)) return null;
                node = current.get("additionalProperties");
                mpath.add("*");
                // `*` names no one value.
                if (inView) value = null;
                continue;
            }

            // An index or `[]`: every item of an array is described alike.
            if (!"array".equals(current.get("type"))) return null;
            node = current.containsKey("items") ? current.get("items") : STRING_ITEMS;
            mpath.add("[]");
            if (inView) {
                List<?> list = Json.list(value);
                value = step.kind == Paths.Kind.INDEX && list != null && step.index < list.size() ? list.get(step.index) : null;
            }
        }

        return new Location(node, mpath, scopes, value, required);
    }
}

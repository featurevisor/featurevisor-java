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

    private final Generations<Map<String, Map<String, Object>>> mutated = new Generations<>();
    private final Generations<Validator> nodes = new Generations<>();
    private volatile Generations<Variants.Known> variants = new Generations<>();
    private final Generations<Engine.Use> uses = new Generations<>();
    /** What was reported for the datafile of {@code reportedRevision}, dropped when the revision changes. */
    private final Set<String> reported = new java.util.HashSet<>();
    /** Keys a request names can be anything, so what is remembered is bounded, and told again past it. */
    private static final int MAX_REPORTED = 1024;
    private int reportedRevision;
    private boolean reportedAny;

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
        // Validations answer through every module phase, which needs the SDK's evaluation contract and its
        // modules' read.
        if (!answers()) {
            close(false);
            throw new IllegalStateException(
                "featurevisor-schemas needs a featurevisor-java whose modules answer package evaluations and read values, "
                    + Schemas.FIRST_RELEASE + " or later.");
        }
        this.api = moduleApi;
        this.stopListening = f.on(FeaturevisorEventName.DATAFILE_SET, details -> {
            mutated.next();
            nodes.next();
            uses.next();
            datafiles.incrementAndGet();
        });
    }

    /** Whether the SDK has the module API's {@code read} beside the answering {@code evaluate}, and a scope that reads values. */
    private static boolean answers() {
        try {
            FeaturevisorModuleApi.class.getMethod("read", PackageEvaluationRequest.class, Function.class);
            // A scope that reads what a condition's valueFrom reads, which keywords and entries' params need.
            PackageEvaluationScope.class.getMethod("read", Map.class);
            // The count of changes, which tells what is kept apart from what a listener has yet to hear of.
            FeaturevisorModuleApi.class.getMethod("getGeneration");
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
        removeModule.run();
        if (named) NAMED.remove(f);
    }

    /**
     * A number that changes when any schema does, whatever revision the datafile gives and before any
     * listener hears of it, since what is kept of one schema can rest on those it references. The entries
     * are compared only once the SDK has counted a change.
     */
    @Override
    public int edition() {
        long now = api.getGeneration();
        Edition seen = this.seen;
        if (now <= seen.generation) return seen.number;
        List<String> keys = api.getEntryKeys(SECTION);
        // Most changes are of the context, which leaves every entry, so they are compared before any is kept.
        boolean same = keys.size() == seen.entries.size();
        for (int index = 0; same && index < keys.size(); index++) {
            String key = keys.get(index);
            same = seen.entries.get(key) == api.getEntry(SECTION, key);
        }
        Map<String, Object> entries = same ? seen.entries : new java.util.HashMap<>();
        if (!same) for (String key : keys) entries.put(key, api.getEntry(SECTION, key));
        synchronized (this) {
            Edition current = this.seen;
            if (now <= current.generation) return current.number;
            // Another thread may have kept newer entries since these were compared.
            if (current != seen) return edition();
            if (!same) {
                // Replaced rather than emptied, so what a walk under way adds goes to the one let go of.
                variants = new Generations<>();
                facts.clear();
                outside.clear();
            }
            this.seen = new Edition(now, same ? current.number : current.number + 1, entries);
            return this.seen.number;
        }
    }

    private static final class Edition {
        final long generation;
        final int number;
        final Map<String, Object> entries;

        Edition(long generation, int number, Map<String, Object> entries) {
            this.generation = generation;
            this.number = number;
            this.entries = entries;
        }
    }

    private volatile Edition seen = new Edition(Long.MIN_VALUE, 0, Map.of());

    /** The entry as the datafile holds it, or null. */
    Map<String, Object> entry(String key) {
        return Json.map(api.getEntry(SECTION, key));
    }

    List<String> keys() {
        // In name order by code point, whatever order the datafile has.
        List<String> keys = new ArrayList<>(api.getEntryKeys(SECTION));
        keys.sort(Derived::compareNames);
        return Collections.unmodifiableList(keys);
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
        edition();
        Map<String, Object> node = entry(key);
        return node == null ? null : new Resolved(node, compile(node));
    }

    /**
     * A node's validator, kept per node and shared by every handle, since a datafile's entries
     * and a view's nodes are the same object for the same mutations.
     */
    @Override
    public Validator compile(Object node) {
        // The value of an open object that allows any value, which no rule judges.
        if (node == ANY_VALUE) return Validator.NONE;
        if (!(node instanceof Map)) return Engine.compileNode(node, this);
        Identity key = new Identity(node);
        Validator validate = nodes.get(key);
        return validate != null ? validate : nodes.putIfAbsent(key, Engine.compileNode(node, this));
    }

    @Override
    public Generations<Variants.Known> variants() {
        return variants;
    }

    @Override
    public Generations<Engine.Use> uses() {
        return uses;
    }

    /** What a schema's rules say of it, each worked out when first asked for, once per edition. */
    final class Facts {
        private final Object entry;
        private final int edition;
        /** The count of changes these were last found current at. */
        private volatile long current;
        private volatile Boolean values;
        private volatile Boolean input;
        private volatile Boolean always;
        private volatile Boolean follows;
        private volatile Boolean contextual;
        private volatile Boolean mutating;
        private volatile Boolean entries;

        private Facts(Object entry, int edition) {
            this.entry = entry;
            this.edition = edition;
        }

        /** Whether the schema's keywords read values, at any node and through references, so its description follows the context. */
        boolean readsValues() {
            Boolean found = values;
            if (found == null) values = found = Views.readsValues(entry, Store.this);
            return found;
        }

        /** Whether it can read a value otherwise than as given: an excluded field, a blank one or trimmed text. */
        boolean readsInput() {
            Boolean found = input;
            if (found == null) input = found = Reading.readsInput(entry, Store.this);
            return found;
        }

        /** Whether it has mutations that read the context alone, which a handle outside a view applies. */
        boolean contextMutates() {
            Boolean found = contextual;
            if (found == null) contextual = found = Views.contextMutates(entry, Store.this);
            return found;
        }

        /** Whether it has {@code issues} entries, which a view's field judges on the whole input. */
        boolean holdsEntries() {
            Boolean found = entries;
            if (found == null) entries = found = Views.holdsEntries(entry, Store.this);
            return found;
        }

        /** Whether it has mutations or variants, so its form data is read again under what it read. */
        boolean readsFormAgain() {
            Boolean found = mutating;
            if (found == null) mutating = found = Views.readsFormAgain(entry, Store.this);
            return found;
        }

        /** Whether it has mutations that always apply, which a handle outside a view describes it with. */
        boolean alwaysChanges() {
            Boolean found = always;
            if (found == null) always = found = Views.alwaysChanges(entry, Store.this);
            return found;
        }

        /** Whether what it says or accepts follows the context, through what its rules read. */
        boolean followsContext() {
            Boolean found = follows;
            if (found == null) follows = found = Views.followsContext(entry, Store.this);
            return found;
        }
    }

    private final Map<String, Facts> facts = new ConcurrentHashMap<>();
    private static final int MAX_FACTS = 1024;
    /** How many datafiles the SDK instance has accepted, for what is reported once for each. */
    private final java.util.concurrent.atomic.AtomicInteger datafiles = new java.util.concurrent.atomic.AtomicInteger();

    /** The facts of the schema the datafile holds for a key, which are none for a key it lacks. */
    Facts facts(String key) {
        // Read before the entry, so an older entry is never kept as a newer count's.
        long now = api.getGeneration();
        Facts found = facts.get(key);
        if (found != null && found.current == now) return found;
        int edition = edition();
        Map<String, Object> entry = entry(key);
        if (entry == null) return new Facts(null, edition);
        // What was kept for another entry is stale, such as one a thread put in after a datafile cleared the facts.
        if (found == null || found.entry != entry || found.edition != edition) {
            found = new Facts(entry, edition);
            if (facts.size() >= MAX_FACTS) facts.clear();
            facts.put(key, found);
        }
        found.current = now;
        return found;
    }

    /** The leaves a schema's conditions read answer with no value, whose {@code input} leaves read nothing. */
    private static final ConditionReader NO_INPUT = path -> ConditionReader.ABSENT;

    private static final class Fingerprint {
        final String version;
        final String stamp;
        final String made;

        Fingerprint(String version, String stamp, String made) {
            this.version = version;
            this.stamp = stamp;
            this.made = made;
        }
    }

    private static final class Outside {
        final Object node;
        final int edition;
        final Views.OutsideReads reads;

        Outside(Object node, int edition, Views.OutsideReads reads) {
            this.node = node;
            this.edition = edition;
            this.reads = reads;
        }
    }

    private final Map<String, Outside> outside = new ConcurrentHashMap<>();
    private final Map<String, Fingerprint> fingerprints = new ConcurrentHashMap<>();

    /** A short digest of text, FNV-1a in base 36, so a version holds what was read without showing it. */
    private static String digest(String text) {
        int hash = 0x811c9dc5;
        for (int index = 0; index < text.length(); index++) {
            hash ^= text.charAt(index);
            hash *= 0x01000193;
        }
        return Long.toString(hash & 0xffffffffL, 36);
    }

    /**
     * The version, and for a schema whose rules read the context, a digest of what they read answers, in a context
     * merged over the instance's, so a change to an attribute nothing reads changes nothing, and no context is held
     * in clear.
     */
    Object contextualVersion(String key, Map<String, Object> given) {
        Object version = version(key);
        if (!(version instanceof String) || !facts(key).followsContext()) return version;
        // Worked out again only once the context, a sticky value or the datafile has changed.
        int edition = edition();
        String stamp = contextVersion() + " " + edition + " " + Engine.textOf(given);
        Fingerprint kept = fingerprints.get(key);
        if (kept != null && kept.version.equals(version) && kept.stamp.equals(stamp)) return kept.made;
        Map<String, Object> entry = entry(key);
        Outside fact = outside.get(key);
        if (fact == null || fact.node != entry || fact.edition != edition) {
            fact = new Outside(entry, edition, Views.outsideReadsOf(entry, this));
            outside.put(key, fact);
        }
        Views.OutsideReads reads = fact.reads;
        List<Object> answers = read(key, given, scope -> {
            List<Object> found = new ArrayList<>();
            for (Object conditions : reads.conditions) {
                try {
                    found.add(scope.match(conditions, NO_INPUT));
                } catch (RuntimeException failure) {
                    found.add("error");
                }
            }
            for (Map<String, Object> source : reads.sources) {
                try {
                    Object value = scope.reader() == null ? null : scope.read(source);
                    found.add(value == ConditionReader.ABSENT ? "undefined" : value);
                } catch (RuntimeException failure) {
                    found.add("error");
                }
            }
            return found;
        });
        String made = version + " " + digest(Engine.textOf(answers));
        if (fingerprints.size() >= MAX_REPORTED) fingerprints.clear();
        fingerprints.put(key, new Fingerprint((String) version, stamp, made));
        return made;
    }

    /**
     * What a schema's package evaluation gives: its context, a matcher for its conditions, with
     * {@code input} leaves reading the value at the node, and a reader for what its keywords name.
     */
    static final class Scope implements Matcher, Keywords.Reader {
        private Map<String, Object> context;
        private final PackageEvaluationScope evaluation;
        /** Set once a condition failed the schema's evaluation, after which nothing it answers counts. */
        boolean failed;

        /** The mutations that matched, by node and value, so one validation asks its evaluation once for each, at most 32 kept. */
        private Object[] asked;
        private int askedCount;
        private static final int MAX_ASKED = 32;

        String recall(Object node, Object value) {
            for (int index = 0; index < askedCount; index++) {
                Object each = asked[index * 3 + 1];
                if (asked[index * 3] == node && (each == value || (value instanceof String && value.equals(each))
                        || (value instanceof Boolean && value.equals(each)))) {
                    return (String) asked[index * 3 + 2];
                }
            }
            return null;
        }

        void remember(Object node, Object value, String matched) {
            if (askedCount >= MAX_ASKED) return;
            if (asked == null) asked = new Object[12];
            else if (askedCount * 3 == asked.length) asked = java.util.Arrays.copyOf(asked, Math.min(asked.length * 2, MAX_ASKED * 3));
            asked[askedCount * 3] = node;
            asked[askedCount * 3 + 1] = value;
            asked[askedCount * 3 + 2] = matched;
            askedCount++;
        }

        Scope(Map<String, Object> context, PackageEvaluationScope evaluation) {
            this.context = context;
            this.evaluation = evaluation;
        }

        /** The context the evaluation's modules left, asked of the evaluation when first needed. */
        Map<String, Object> context() {
            Map<String, Object> found = context;
            if (found == null) context = found = evaluation.getContext();
            return found;
        }

        /** What a keyword reads in the evaluation, or null for an evaluation that never began. */
        Keywords.Reader reader() {
            return evaluation == null ? null : this;
        }

        @Override
        public Object read(Map<String, Object> source) {
            try {
                return evaluation.read(source);
            } catch (RuntimeException failure) {
                failed = true;
                throw failure;
            }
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
            callback.apply(new Scope(null, scope)));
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
            Scope schema = new Scope(null, scope);
            try {
                return callback.apply(schema);
            } catch (RuntimeException | Error error) {
                // A value too deep for this thread's stack is the value's failure, which fails closed as the evaluation does.
                if (!schema.failed && !(error instanceof StackOverflowError)) thrown = error;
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
            if (byId.size() >= Engine.MAX_COMBINATIONS) byId.clear();
            Map<String, Object> existing = byId.putIfAbsent(id, rules);
            if (existing != null) rules = existing;
        }
        return rules;
    }

    /**
     * A number that changes when the SDK instance's context or sticky values do, which a view's
     * conditions read, and with every datafile it accepts, since one that keeps its revision can
     * still change a segment or a variable they read.
     */
    long contextVersion() {
        return api.getGeneration();
    }

    /** Reports a diagnostic once per id and datafile revision. */
    private void once(String id, FeaturevisorDiagnostic diagnostic) {
        synchronized (reported) {
            // The counter of datafiles set, since a datafile set again with the same revision is a new one.
            int revision = datafiles.get();
            if (!reportedAny || revision != reportedRevision) {
                reportedAny = true;
                reportedRevision = revision;
                reported.clear();
            }
            if (reported.size() >= MAX_REPORTED) reported.clear();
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
            .message("Schema " + Json.stringify(schema) + " fails the value closed, since its references nest more than "
                + Engine.MAX_REFERENCE_DEPTH + " deep in the value, or come back to it at the same value.")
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

    @Override
    public void keywordUnsupported(String schema, String keyword, String format) {
        String name = Json.stringify(schema);
        Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("schemaKey", schema);
        details.put("keyword", keyword);
        if (format != null) details.put("format", format);
        once("keyword\0" + schema + "\0" + keyword + "\0" + format, new FeaturevisorDiagnostic()
            .level(FeaturevisorLogLevel.ERROR)
            .code("schema_keyword_unsupported")
            .message("Schema " + name + " uses " + (format != null ? "format " + Json.stringify(format) : "keyword " + Json.stringify(keyword))
                + ", which this release of featurevisor-schemas does not read, so the values it applies to fail closed."
                + " Upgrade the package, or keep the keyword out of what this application's target delivers.")
            .details(details));
    }

    /** The readers a schema's conditions take, whose names say which leaves the SDK knows. */
    private static final Map<String, ConditionReader> SCHEMA_READERS = Map.of("input", path -> ConditionReader.ABSENT);

    @Override
    public String unsupportedCondition(Object conditions) {
        return api.findUnsupportedCondition(conditions, SCHEMA_READERS);
    }

    @Override
    public void conditionsUnsupported(String schema, String construct) {
        Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("schemaKey", schema);
        details.put("keyword", "conditions");
        details.put("construct", construct);
        once("conditions\0" + schema + "\0" + construct, new FeaturevisorDiagnostic()
            .level(FeaturevisorLogLevel.ERROR)
            .code("schema_keyword_unsupported")
            .message("Schema " + Json.stringify(schema) + " has conditions with " + construct + ", which this release of the SDK does not read,"
                + " so the values they apply to fail closed rather than pass a rule that would refuse them."
                + " Upgrade the SDK, or keep the conditions out of what this application's target delivers.")
            .details(details));
    }

    @Override
    public void readFailed(Keywords.Problem problem, String schema) {
        Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("schemaKey", schema);
        details.put("keyword", problem.keyword);
        details.put("read", problem.read);
        boolean missing = problem.code.equals("schema_read_missing");
        once(problem.code + "\0" + schema + "\0" + problem.keyword + "\0" + problem.read, new FeaturevisorDiagnostic()
            .level(FeaturevisorLogLevel.ERROR)
            .code(problem.code)
            .message("Keyword " + problem.keyword + " of schema " + Json.stringify(schema) + " reads " + problem.read
                + (missing ? ", which has no value, so the values it applies to fail closed. Give it one, or say what the keyword does without it with ifMissing."
                    : ", whose value it cannot use, so the values it applies to fail closed."))
            .details(details));
    }

    @Override
    public void readSkipped(String schema, String keyword, String read) {
        // Every validation that runs without a limit says so, for telemetry that counts them.
        Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("schemaKey", schema);
        details.put("keyword", keyword);
        details.put("read", read);
        api.reportDiagnostic(new FeaturevisorDiagnostic()
            .level(FeaturevisorLogLevel.DEBUG)
            .code("schema_read_skipped")
            .message("Schema " + Json.stringify(schema) + " validated without " + keyword + ", since " + read + " has no value.")
            .details(details));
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
        /** The field's value in a view's values, or {@link ConditionReader#ABSENT}. */
        final Object value;
        /** Whether the object the field sits in requires it, after that object's mutations in a view. */
        final boolean required;
        /** The key beside the field, in a view's values, that brings it along through {@code dependentRequired}. */
        final String dependentOn;
        /** The object the field sits in, in a view's values. */
        final Object around;
        /** Whether the field, or one it sits in, is excluded. */
        final boolean excluded;
        /** Whether the path names no one value, outside a view or past {@code []} or {@code *}, so any variant can be there. */
        final boolean open;
        /** Whether an object the field sits in is read only, which makes the field read only too. */
        final boolean readOnly;

        Location(Object node, List<String> mpath, List<Messages.Scope> scopes, Object value, boolean required, String dependentOn,
                Object around, boolean excluded, boolean open) {
            this(node, mpath, scopes, value, required, dependentOn, around, excluded, open, false);
        }

        Location(Object node, List<String> mpath, List<Messages.Scope> scopes, Object value, boolean required, String dependentOn,
                Object around, boolean excluded, boolean open, boolean readOnly) {
            this.readOnly = readOnly;
            this.node = node;
            this.mpath = mpath;
            this.scopes = scopes;
            this.value = value;
            this.required = required;
            this.dependentOn = dependentOn;
            this.around = around;
            this.excluded = excluded;
            this.open = open;
        }
    }

    /** The node of every item of an array without {@code items}, one object so a cache keyed by node hits. */
    private static final Map<String, Object> STRING_ITEMS = Map.of("type", "string");

    /** How a view walks: its values, from which step they apply, and what applies a node's matching mutations. */
    static final class Walk {
        final Object value;
        final int from;
        final Views.Adjust adjust;
        /** Whether it has no values, and only applies the mutations that always do. */
        final boolean open;

        Walk(Object value, int from, Views.Adjust adjust) {
            this(value, from, adjust, false);
        }

        Walk(Object value, int from, Views.Adjust adjust, boolean open) {
            this.value = value;
            this.from = from;
            this.adjust = adjust;
            this.open = open;
        }
    }

    /** A map's value for a key, or {@link ConditionReader#ABSENT} for a key it lacks and for anything but a map. */
    static Object childValue(Object value, String key) {
        if (!(value instanceof Map)) return ConditionReader.ABSENT;
        Object found = ((Map<?, ?>) value).get(key);
        return found != null || ((Map<?, ?>) value).containsKey(key) ? found : ConditionReader.ABSENT;
    }

    /** The value of an open object that allows any value, {@code additionalProperties: true}, which no rule judges. */
    private static final Map<String, Object> ANY_VALUE = Collections.unmodifiableMap(new java.util.LinkedHashMap<>());

    /**
     * The node of an open object's values: its {@code additionalProperties} schema, or any value where it is
     * {@code true}, though not in variants no value has chosen, whose {@code true} only says nobody can tell an
     * extra key yet.
     */
    private static Object valuesNode(Map<String, Object> node) {
        Object additional = node.get("additionalProperties");
        if (additional instanceof Map) return additional;
        return Boolean.TRUE.equals(additional) && !(node instanceof Variants.Unchosen) ? ANY_VALUE : null;
    }

    private static boolean hasField(Map<String, Object> node, String key) {
        return node.get("properties") instanceof Map && ((Map<?, ?>) node.get("properties")).containsKey(key);
    }

    /**
     * Follows a path from a node, through references, {@code properties}, array items and the values an
     * open object allows. It stops at {@code oneOf}, and gives null for a path the schema does not
     * describe. In a view, each node on the way, and each schema it references, has its matching
     * mutations applied for the value there.
     */
    static Location locate(Resolver resolve, Object root, List<Paths.Step> steps, List<String> startMpath,
            List<Messages.Scope> startScopes, Walk walk) {
        // The schema itself, which most validations are of, has nothing to walk.
        if (steps.isEmpty() && startMpath.isEmpty() && startScopes.isEmpty()) {
            return new Location(root, List.of(), List.of(), walk != null ? walk.value : ConditionReader.ABSENT, false, null, null,
                false, walk == null || walk.open);
        }
        Object node = root;
        Object value = walk != null ? walk.value : ConditionReader.ABSENT;
        boolean required = false;
        String dependentOn = null;
        Object around = null;
        boolean excluded = false;
        boolean readOnly = false;
        boolean open = walk == null || walk.open;
        List<String> mpath = new ArrayList<>(startMpath);
        List<Messages.Scope> scopes = new ArrayList<>(startScopes);

        for (int index = 0; index < steps.size(); index++) {
            Paths.Step step = steps.get(index);
            boolean inView = walk != null && index >= walk.from;
            Views.Adjust adjust = inView ? walk.adjust : null;
            required = false;
            dependentOn = null;
            // The node's messages, then those of each schema it references, at the same depth.
            List<String> seen = new ArrayList<>();
            // A nullable branch can lead back to the node it is in, which no path goes through.
            List<Object> passed = new ArrayList<>();
            Object resolved = adjust != null ? adjust.apply(node, value) : node;
            // An object that is read only makes every field inside it read only, as excluded reaches them.
            readOnly = readOnly || Boolean.TRUE.equals(Json.get(Engine.annotationsOf(node, resolve), "readOnly"))
                || Boolean.TRUE.equals(Json.get(Json.get(resolved, "annotations"), "readOnly"));
            Map<String, Object> current;
            while (true) {
                current = Json.map(resolved);
                if (current == null) return null;
                // Variants of variants are new objects each time, so the count stops them too.
                if (passed.size() > Engine.MAX_REFERENCE_DEPTH) return null;
                for (Object each : passed) if (each == current) return null;
                passed.add(current);
                Map<String, Object> messages = Json.map(current.get("messages"));
                if (messages != null) scopes.add(new Messages.Scope(messages, mpath.size()));
                String key = Json.string(current.get("schema"));
                Map<String, Object> variant = key != null ? null : Variants.variantFor(current, value, resolve);
                if (variant != null && step.kind == Paths.Kind.KEY && !hasField(variant, step.key)) {
                    Map<String, Object> other = Variants.variantWith(current, step.key, resolve);
                    // In a view, a field of a variant the value does not say it is does not apply.
                    if (other != null && hasField(other, step.key)) {
                        variant = other;
                        excluded = excluded || (inView && !open);
                    }
                }
                // An object that can be null has the fields of its other branch.
                Map<String, Object> inner = variant != null ? variant : key == null ? Derived.nullableOf(current, resolve, null) : null;
                if (inner != null) {
                    resolved = adjust != null ? adjust.apply(inner, value) : inner;
                    continue;
                }
                if (current.get("oneOf") instanceof List) return null;
                if (key == null) break;
                if (seen.contains(key)) return null;
                seen.add(key);
                Object target = Engine.referenceOf(current, resolve);
                resolved = adjust != null ? adjust.apply(target, value) : target;
            }

            if (step.kind == Paths.Kind.KEY) {
                Map<String, Object> properties = Json.map(current.get("properties"));
                // A key the object requires is required whatever `properties` holds.
                required = current.get("required") instanceof List && ((List<?>) current.get("required")).contains(step.key);
                if (!required && current.get("dependentRequired") instanceof Map) {
                    Map<String, String> keys = Engine.requiredKeys(current, value);
                    required = keys.containsKey(step.key);
                    dependentOn = keys.get(step.key);
                }
                if (properties != null && properties.containsKey(step.key)) {
                    node = properties.get(step.key);
                    // A view that starts at a field has no input for what is around it, so only what is inside it
                    // can say the field does not apply, and it is judged rather than let through.
                    excluded = excluded || (Boolean.TRUE.equals(Json.get(node, "excluded")) && (walk == null || index >= walk.from));
                    mpath.add(step.key);
                } else if (valuesNode(current) != null) {
                    node = valuesNode(current);
                    mpath.add("*");
                } else {
                    return null;
                }
                if (inView) {
                    around = value;
                    value = childValue(value, step.key);
                }
                continue;
            }

            if (step.kind == Paths.Kind.VALUES) {
                if (valuesNode(current) == null) return null;
                node = valuesNode(current);
                mpath.add("*");
                // `*` names no one value.
                open = true;
                if (inView) {
                    around = value;
                    value = ConditionReader.ABSENT;
                }
                continue;
            }

            // An index or `[]`: every item of an array is described alike.
            if (!"array".equals(current.get("type"))) return null;
            node = current.containsKey("items") ? current.get("items") : STRING_ITEMS;
            mpath.add("[]");
            open = open || step.kind == Paths.Kind.ITEMS;
            if (inView) {
                List<?> list = Json.list(value);
                value = step.kind == Paths.Kind.INDEX && list != null && step.index < list.size() ? list.get(step.index) : ConditionReader.ABSENT;
            }
        }

        return new Location(node, mpath, scopes, value, required, dependentOn, around, excluded, open, readOnly);
    }

    /**
     * A path's steps with {@code *} for each key an open object does not list, as the paths of what rules
     * read name one. A path the schema does not describe is as it was.
     */
    static List<Paths.Step> withOpenKeys(Resolver resolve, Object root, List<Paths.Step> steps) {
        Location found = locate(resolve, root, steps, List.of(), List.of(), null);
        if (found == null || !found.mpath.contains("*")) return steps;
        List<Paths.Step> general = new ArrayList<>(steps);
        for (int at = 0; at < general.size(); at++) {
            if (general.get(at).kind == Paths.Kind.KEY && found.mpath.get(at).equals("*")) general.set(at, Paths.Step.VALUES);
        }
        return general;
    }
}

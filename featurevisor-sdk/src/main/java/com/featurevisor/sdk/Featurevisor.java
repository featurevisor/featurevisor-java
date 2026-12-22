package com.featurevisor.sdk;

import com.featurevisor.sdk.DatafileContent;
import com.featurevisor.sdk.Feature;
import com.featurevisor.sdk.EvaluatedFeature;
import com.featurevisor.sdk.EvaluatedFeatures;
import com.featurevisor.sdk.VariableType;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.HashMap;
import java.util.Collections;
import java.util.List;
import java.util.ArrayList;
import java.util.UUID;

/**
 * Main Featurevisor SDK class
 * Provides the primary interface for feature flag evaluation and factory methods
 */
public class Featurevisor {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    // from options
    private final Object stateLock = new Object();
    private volatile Map<String, Object> context = new HashMap<>();
    private DiagnosticReporter diagnostics;
    private volatile Map<String, Object> stickyFeatures;
    private volatile Map<String, Object> stickyVariables;
    private final java.util.concurrent.atomic.AtomicLong stateGeneration = new java.util.concurrent.atomic.AtomicLong();
    private FeaturevisorDiagnosticHandler onDiagnostic;
    private volatile boolean closed = false;

    // internally created
    private volatile InstanceEvaluationDataProvider evaluationData;
    private ModulesManager modulesManager;
    private Emitter emitter;
    private final List<ModuleDiagnosticSubscription> moduleDiagnosticSubscriptions = new java.util.concurrent.CopyOnWriteArrayList<>();

    private static final DatafileContent emptyDatafile;

    static {
        emptyDatafile = new DatafileContent();
        emptyDatafile.setSchemaVersion("2");
        emptyDatafile.setRevision("unknown");
        emptyDatafile.setSegments(new HashMap<>());
        emptyDatafile.setFeatures(new HashMap<>());
    }

    /**
     * Factory methods
     */
    public static Featurevisor createFeaturevisor(FeaturevisorOptions options) {
        if (options == null) {
            options = new FeaturevisorOptions();
        }
        return new Featurevisor(options);
    }

    public static Featurevisor createFeaturevisor() {
        return createFeaturevisor(new FeaturevisorOptions());
    }

    /**
     * Options for creating an instance
     */
    public static class FeaturevisorOptions {
        private DatafileContent datafile;
        private String datafileString;
        private Map<String, Object> context;
        private FeaturevisorLogLevel logLevel;
        private Map<String, Object> stickyFeatures;
        private Map<String, Object> stickyVariables;
        private List<FeaturevisorModule> modules;
        private FeaturevisorDiagnosticHandler onDiagnostic;

        public FeaturevisorOptions() {}

        // Getters
        public DatafileContent getDatafile() { return datafile; }
        public String getDatafileString() { return datafileString; }
        public Map<String, Object> getContext() { return context; }
        public FeaturevisorLogLevel getLogLevel() { return logLevel; }
        public Map<String, Object> getStickyFeatures() { return stickyFeatures; }
        public Map<String, Object> getStickyVariables() { return stickyVariables; }
        public List<FeaturevisorModule> getModules() { return modules; }
        public FeaturevisorDiagnosticHandler getOnDiagnostic() { return onDiagnostic; }

        // Setters
        public void setDatafile(DatafileContent datafile) { this.datafile = datafile; }
        public void setDatafileString(String datafileString) { this.datafileString = datafileString; }
        public void setContext(Map<String, Object> context) { this.context = context; }
        public void setLogLevel(FeaturevisorLogLevel logLevel) { this.logLevel = logLevel; }
        public void setStickyFeatures(Map<String, Object> value) { this.stickyFeatures = value; }
        public void setStickyVariables(Map<String, Object> value) { this.stickyVariables = value; }
        public void setModules(List<FeaturevisorModule> modules) { this.modules = modules; }
        public void setOnDiagnostic(FeaturevisorDiagnosticHandler onDiagnostic) { this.onDiagnostic = onDiagnostic; }

        // Builder pattern methods
        public FeaturevisorOptions datafile(DatafileContent datafile) {
            this.datafile = datafile;
            return this;
        }

        public FeaturevisorOptions datafileString(String datafileString) {
            this.datafileString = datafileString;
            return this;
        }

        public FeaturevisorOptions context(Map<String, Object> context) {
            this.context = context;
            return this;
        }

        public FeaturevisorOptions logLevel(FeaturevisorLogLevel logLevel) {
            this.logLevel = logLevel;
            return this;
        }

        public FeaturevisorOptions stickyFeatures(Map<String, Object> value) { this.stickyFeatures = value; return this; }
        public FeaturevisorOptions stickyVariables(Map<String, Object> value) { this.stickyVariables = value; return this; }

        public FeaturevisorOptions modules(List<FeaturevisorModule> modules) {
            this.modules = modules;
            return this;
        }

        public FeaturevisorOptions onDiagnostic(FeaturevisorDiagnosticHandler onDiagnostic) {
            this.onDiagnostic = onDiagnostic;
            return this;
        }
    }

    private static class ModuleDiagnosticSubscription {
        private final String id;
        private final String moduleId;
        private final FeaturevisorDiagnosticHandler handler;
        private final FeaturevisorLogLevel logLevel;

        ModuleDiagnosticSubscription(String moduleId, FeaturevisorDiagnosticHandler handler, FeaturevisorLogLevel logLevel) {
            this.id = UUID.randomUUID().toString();
            this.moduleId = moduleId;
            this.handler = handler;
            this.logLevel = logLevel != null ? logLevel : FeaturevisorLogLevel.INFO;
        }
    }

    /**
     * Options for overriding evaluation behavior
     */
    public static class OverrideOptions {
        private Map<String, Object> stickyFeatures;
        private Map<String, Object> stickyVariables;
        private EvaluateOptions.StickySource stickySource;
        private String defaultVariationValue;
        private Object defaultVariableValue;
        private boolean defaultVariableValueSet;
        /** Set on the reads a bulk getter makes for its result, which observers see as {@code bulk}. */
        private boolean bulk;

        public OverrideOptions() {}

        /** A copy for a bulk getter's own reads, leaving the caller's options as they are. */
        OverrideOptions forBulk() {
            OverrideOptions copy = new OverrideOptions();
            copy.stickyFeatures = stickyFeatures;
            copy.stickyVariables = stickyVariables;
            copy.stickySource = stickySource;
            copy.defaultVariationValue = defaultVariationValue;
            copy.defaultVariableValue = defaultVariableValue;
            copy.defaultVariableValueSet = defaultVariableValueSet;
            copy.bulk = true;
            return copy;
        }

        // Getters
        Map<String, Object> getInternalStickyFeatures() { return stickyFeatures; }
        Map<String, Object> getInternalStickyVariables() { return stickyVariables; }
        EvaluateOptions.StickySource getInternalStickySource() { return stickySource; }
        public String getDefaultVariationValue() { return defaultVariationValue; }
        public Object getDefaultVariableValue() { return defaultVariableValue; }
        public boolean hasDefaultVariableValue() { return defaultVariableValueSet; }

        // Setters
        void setInternalStickyFeatures(Map<String, Object> value) { this.stickyFeatures = value; }
        void setInternalStickyVariables(Map<String, Object> value) { this.stickyVariables = value; }
        void setInternalStickySource(EvaluateOptions.StickySource value) { this.stickySource = value; }
        public void setDefaultVariationValue(String defaultVariationValue) { this.defaultVariationValue = defaultVariationValue; }
        public void setDefaultVariableValue(Object defaultVariableValue) {
            this.defaultVariableValue = defaultVariableValue;
            this.defaultVariableValueSet = true;
        }

        // Builder pattern methods
        public OverrideOptions defaultVariationValue(String defaultVariationValue) {
            this.defaultVariationValue = defaultVariationValue;
            return this;
        }

        public OverrideOptions defaultVariableValue(Object defaultVariableValue) {
            this.defaultVariableValue = defaultVariableValue;
            this.defaultVariableValueSet = true;
            return this;
        }
    }

    /** Options used only when spawning a child instance. */
    public static class SpawnOptions {
        private Map<String, Object> stickyFeatures;
        private Map<String, Object> stickyVariables;

        public Map<String, Object> getStickyFeatures() { return stickyFeatures; }
        public Map<String, Object> getStickyVariables() { return stickyVariables; }
        public void setStickyFeatures(Map<String, Object> value) { this.stickyFeatures = value; }
        public void setStickyVariables(Map<String, Object> value) { this.stickyVariables = value; }
        public SpawnOptions stickyFeatures(Map<String, Object> value) { this.stickyFeatures = value; return this; }
        public SpawnOptions stickyVariables(Map<String, Object> value) { this.stickyVariables = value; return this; }
    }

    /**
     * Constructor
     */
    private Featurevisor(FeaturevisorOptions options) {
        // from options
        if (options.getContext() != null) {
            this.context = new HashMap<>(options.getContext());
        }

        this.diagnostics = DiagnosticReporter.createDiagnosticReporter(new DiagnosticReporter.DiagnosticReporterOptions()
            .level(options.getLogLevel() != null ? options.getLogLevel() : FeaturevisorLogLevel.INFO)
            .interest(this::hasDiagnosticInterest)
            .handler((level, message, details) -> {
                if (!hasDiagnosticInterest(level)) {
                    return;
                }
                Map<String, Object> normalizedDetails = details != null ? new HashMap<>(details) : new HashMap<>();
                Object explicitCode = normalizedDetails.remove("code");
                Object originalError = normalizedDetails.remove("originalError");
                Object evaluationValue = normalizedDetails.get("evaluation");
                if (evaluationValue instanceof Evaluation) {
                    Evaluation evaluation = (Evaluation) evaluationValue;
                    normalizedDetails = new HashMap<>();
                    normalizedDetails.put("featureKey", evaluation.getFeatureKey());
                    normalizedDetails.put("variableKey", evaluation.getVariableKey());
                    normalizedDetails.put("reason", evaluation.getReason());
                    normalizedDetails.put("evaluation", evaluation);
                }
                Object reason = normalizedDetails.get("reason");
                String code = explicitCode != null ? explicitCode.toString() : (reason != null ? reason.toString() : message);
                if ("feature is deprecated".equals(message)) code = "deprecated_feature";
                if ("variable is deprecated".equals(message)) code = "deprecated_variable";
                if ("feature not found".equals(message)) code = "feature_not_found";
                if ("variable schema not found".equals(message)) code = "variable_not_found";
                if ("no variations".equals(message)) code = "no_variations";
                if ("invalid bucketBy".equals(message)) code = "invalid_bucket_by";
                if ("Error parsing conditions".equals(message)) code = "conditions_parse_error";
                if ("error during evaluation".equals(message)) code = "evaluation_error";
                reportDiagnostic(new FeaturevisorDiagnostic(level, code, message)
                    .details(normalizedDetails)
                    .originalError(originalError), null);
            }));

        this.emitter = new Emitter();
        this.stickyFeatures = options.getStickyFeatures();
        this.stickyVariables = options.getStickyVariables();
        this.onDiagnostic = options.getOnDiagnostic();

        // datafile
        this.evaluationData = new InstanceEvaluationDataProvider(new InstanceEvaluationDataProvider.InstanceEvaluationDataProviderOptions()
            .datafile(emptyDatafile)
            .diagnostics(this.diagnostics));

        this.modulesManager = new ModulesManager(new ModulesManager.ModulesManagerOptions()
            .modules(options.getModules() != null ? options.getModules() : new ArrayList<>())
            .diagnosticReporter(this::reportDiagnostic)
            .moduleApiFactory(this::createModuleApi)
            .clearModuleDiagnosticSubscriptions(this::clearModuleDiagnosticSubscriptions)
            .datafile(() -> this.evaluationData));

        if (options.getDatafile() != null) {
            setDatafile(options.getDatafile(), true);
        } else if (options.getDatafileString() != null) {
            setDatafile(options.getDatafileString(), true);
        }

        reportDiagnostic(new FeaturevisorDiagnostic()
            .level(FeaturevisorLogLevel.INFO)
            .code("sdk_initialized")
            .message("SDK initialized"), null);
    }

    /**
     * Set log level
     */
    public void setLogLevel(FeaturevisorLogLevel level) {
        this.diagnostics.setLevel(level);
    }

    private FeaturevisorModuleApi createModuleApi(FeaturevisorModule module) {
        return new FeaturevisorModuleApi() {
            @Override
            public String getRevision() {
                return Featurevisor.this.getRevision();
            }

            @Override
            public long getGeneration() {
                // Both only grow, so their sum does.
                return stateGeneration.get() + modulesManager.getRevision();
            }

            @Override
            public Runnable onDiagnostic(FeaturevisorDiagnosticHandler handler) {
                return onDiagnostic(handler, new FeaturevisorModuleDiagnosticOptions());
            }

            @Override
            public Runnable onDiagnostic(FeaturevisorDiagnosticHandler handler, FeaturevisorModuleDiagnosticOptions options) {
                if (handler == null) {
                    return () -> {};
                }

                ModuleDiagnosticSubscription subscription = new ModuleDiagnosticSubscription(
                    module.getId(),
                    handler,
                    options != null ? options.getLogLevel() : FeaturevisorLogLevel.INFO
                );
                moduleDiagnosticSubscriptions.add(subscription);

                return () -> moduleDiagnosticSubscriptions.removeIf(item -> item.id.equals(subscription.id));
            }

            @Override
            public void reportDiagnostic(FeaturevisorDiagnostic diagnostic) {
                Featurevisor.this.reportDiagnostic(diagnostic, module);
            }

            @Override
            public Object getEntry(String section, String key) {
                Map<String, Object> entries = Featurevisor.this.evaluationData.getSection(section);
                return entries != null && key != null ? entries.get(key) : null;
            }

            @Override
            public List<String> getEntryKeys(String section) {
                Map<String, Object> entries = Featurevisor.this.evaluationData.getSection(section);
                return entries != null ? new ArrayList<>(entries.keySet()) : new ArrayList<>();
            }

            @Override
            public boolean matchConditions(Object conditions, Map<String, Object> context, MatchConditionsOptions options) {
                return Featurevisor.this.matchConditions(conditions, context, options, module);
            }

            @Override
            public String findUnsupportedCondition(Object conditions, Map<String, ConditionReader> readers) {
                try {
                    Object parsed = conditions instanceof String && Normalize.stringified((String) conditions)
                        ? Featurevisor.this.evaluationData.parseConditionsIfStringified(conditions)
                        : conditions;
                    return parsed instanceof Map || parsed instanceof List
                        ? Supported.find(parsed, readers == null ? Map.of() : readers) : null;
                } catch (RuntimeException unreadable) {
                    // Text that is no JSON, such as a segment key, is a construct every SDK knows.
                    return null;
                }
            }

            @Override
            public Evaluation evaluate(PackageEvaluationRequest request,
                    java.util.function.Function<PackageEvaluationScope, PackageAnswer> callback) {
                return (Evaluation) Featurevisor.this.evaluatePackage(request, callback, true);
            }

            @Override
            @SuppressWarnings("unchecked")
            public <T> T read(PackageEvaluationRequest request, java.util.function.Function<PackageEvaluationScope, T> callback) {
                return (T) Featurevisor.this.evaluatePackage(request, callback, false);
            }
        };
    }

    /**
     * A package's evaluation of one of its own entries, for the module API's {@code read} and,
     * strict, its {@code evaluate}. The request's context is merged over the instance's and
     * every module's {@code beforeEvaluation} runs in the evaluation's session, then the callback
     * runs with the scope. {@code read} returns what the callback returns. {@code evaluate}
     * keeps the first failure, a module's or a condition's, fails every condition after it, and
     * answers through {@code afterEvaluation} and {@code observeEvaluation}, with {@code error}
     * after any failure.
     */
    private Object evaluatePackage(PackageEvaluationRequest request,
            java.util.function.Function<PackageEvaluationScope, ?> callback, boolean strict) {
        String type = request.getType();
        String key = request.getKey();
        EvaluateOptions options = getEvaluationDependencies(request.getContext(), null).type(type).key(key);
        // The instance's own, as a getter's are, whatever options a module's beforeEvaluation returns.
        ModulesManager modules = options.getModulesManager();
        PackageScope scope = new PackageScope(options, strict);
        Evaluation evaluation;
        try {
            EvaluateOptions evaluated = options;
            RuntimeException failure = null;
            // Modules run in the evaluation's session, as a getter's do. Without a beforeEvaluation hook
            // there is nothing to run, and the session waits for the first condition or read that needs it.
            if (modules.hasBeforeHooks()) {
                scope.hooked = true;
                scope.begin();
                try {
                    evaluated = Evaluate.beforeModules(options);
                } catch (Throwable error) {
                    RuntimeException thrown = Evaluate.uncheckedFailureOf(error);
                    if (strict) failure = thrown;
                    else reportPackageError("beforeEvaluation failed", type, key, thrown);
                }
            }
            scope.options = evaluated;
            scope.failure = failure;
            if (!strict) return callback.apply(scope);
            try {
                Object answer = failure == null ? callback.apply(scope) : null;
                // A failure, a module's or a condition's, fails the answer whatever the callback did with it.
                if (scope.failure != null) throw scope.failure;
                PackageAnswer answered = answerOf(answer, type, key);
                evaluation = new Evaluation().type(type).key(key).reason(answered.getReason()).details(answered.getDetails());
                // Without a hook, afterEvaluation leaves a package's evaluation as it is.
                if (modules.hasAfterHooks()) evaluation = modules.executeAfterModules(evaluation, evaluated);
            } catch (Throwable thrown) {
                Exception cause = scope.failure != null ? scope.failure : Evaluate.failureOf(thrown);
                evaluation = new Evaluation().type(type).key(key).reason(Evaluation.REASON_ERROR).error(cause);
                reportPackageError("Package evaluation failed", type, key, cause);
            }
        } finally {
            scope.end();
        }
        if (modules.observes()) {
            modules.observe(evaluation, scope.options.getContext(), ObserveEvaluationOptions.SOURCE_APPLICATION);
        }
        return evaluation;
    }

    /**
     * The callback's answer, or an error for one that answered no reason, as one written for
     * {@code read} would, or answered {@code error}, which a package throws instead, so every
     * {@code error} evaluation has its error.
     */
    private static PackageAnswer answerOf(Object answer, String type, String key) {
        if (!(answer instanceof PackageAnswer) || ((PackageAnswer) answer).getReason() == null) {
            throw new IllegalStateException("The callback of evaluate for " + type + " \"" + key + "\" answered no reason. "
                + "Answer a PackageAnswer with a reason, or use read for a result that is not an answer.");
        }
        if (Evaluation.REASON_ERROR.equals(((PackageAnswer) answer).getReason())) {
            throw new IllegalStateException("The callback of evaluate for " + type + " \"" + key + "\" answered error. "
                + "Throw the error instead.");
        }
        return (PackageAnswer) answer;
    }

    /**
     * What a package evaluation's callback reads with: the context its modules left, and its
     * conditions, answered in its one session. In {@code evaluate} it keeps the first failure
     * and throws it from every later condition.
     */
    private final class PackageScope implements PackageEvaluationScope {
        private EvaluateOptions options;
        private Map<String, Object> context;
        private EvaluationSession session;
        private boolean ownsRoot;
        /** Whether modules' beforeEvaluation ran, which read the sticky values already. */
        private boolean hooked;
        /** One copy for every condition and read of the evaluation, made when the first needs it, with each call's readers set while it runs. */
        private EvaluateOptions copy;
        private final boolean strict;
        private RuntimeException failure;

        PackageScope(EvaluateOptions options, boolean strict) {
            this.options = options;
            this.strict = strict;
        }

        /** Opens the evaluation's session, which an evaluation that reads nothing never needs. */
        void begin() {
            if (session != null) return;
            session = options.getSession();
            // One session for every condition the package answers in this evaluation.
            ownsRoot = session.beginRoot(DependencyOf.ofEntry(options.getType(), options.getKey()));
            session.retainCallbackOptions(options);
        }

        void end() {
            if (session != null && ownsRoot) session.endRoot();
        }

        private EvaluateOptions copy() {
            if (copy == null) {
                begin();
                // What beforeEvaluation would have read, for conditions that read sticky values.
                if (!hooked) options.refreshSticky();
                copy = options.copy();
            }
            return copy;
        }

        @Override
        public Map<String, Object> getContext() {
            if (context == null) {
                context = Collections.unmodifiableMap(options.getContext() != null ? options.getContext() : new HashMap<>());
            }
            return context;
        }

        @Override
        public boolean matchConditions(Object conditions, Map<String, ConditionReader> readers) {
            if (failure != null) throw failure;
            String type = options.getType();
            String key = options.getKey();
            // The copy has this call's readers, in the same session.
            EvaluateOptions dependencies = copy();
            // A reader can call the scope again, so what this call replaces is put back, not cleared.
            Map<String, ConditionReader> previous = dependencies.getReaders();
            dependencies.readers(readers == null || readers.isEmpty() ? null : readers);
            try {
                Object parsed = conditions instanceof String && Normalize.stringified((String) conditions)
                    ? dependencies.getInstanceEvaluationDataProvider().parseConditionsIfStringified(conditions)
                    : conditions;
                if (packageConditionsUnsupported(parsed, dependencies, type, key)) return false;
                boolean matched = Evaluate.conditionsAreMatched(parsed, dependencies);
                session.throwIfFatal();
                return matched;
            } catch (Throwable error) {
                RuntimeException thrown = Evaluate.uncheckedFailureOf(error);
                if (strict) {
                    // The evaluation fails once, reported when it answers.
                    failure = thrown;
                    throw failure;
                }
                // Conditions that ran out of stack were not answered, which is never the same as not matching.
                if (error instanceof StackOverflowError) throw thrown;
                // A read answers each condition alone, so the next one answers after this failure.
                session.clearFatal();
                reportPackageError("matchConditions failed", type, key, thrown);
                return false;
            } finally {
                dependencies.readers(previous);
            }
        }

        @Override
        public Object read(Map<String, Object> source) {
            if (failure != null) throw failure;
            String type = options.getType();
            String key = options.getKey();
            // Readers answer a match's leaves only, so a read never goes through one.
            EvaluateOptions dependencies = copy();
            Map<String, ConditionReader> previous = dependencies.getReaders();
            dependencies.readers(null);
            try {
                Object value = Evaluate.read(source, dependencies);
                session.throwIfFatal();
                return value;
            } catch (Throwable error) {
                RuntimeException thrown = Evaluate.uncheckedFailureOf(error);
                if (strict) {
                    failure = thrown;
                    throw failure;
                }
                session.clearFatal();
                reportPackageError("read failed", type, key, thrown);
                return ConditionReader.ABSENT;
            } finally {
                dependencies.readers(previous);
            }
        }
    }

    /**
     * Whether a package's conditions hold a construct neither this SDK nor the package's readers
     * know, so they do not match. Each conditions object is checked once per datafile and set of
     * reader names, since a leaf only a reader answers is unknown without it. Each entry, by the
     * package's type and key, reports a construct once per datafile and set of reader names, so
     * two entries with the same conditions both say they are affected.
     */
    private boolean packageConditionsUnsupported(Object conditions, EvaluateOptions dependencies, String type, String key) {
        if (!(conditions instanceof Map) && !(conditions instanceof List)) return false;
        InstanceEvaluationDataProvider data = dependencies.getInstanceEvaluationDataProvider();
        Map<String, ConditionReader> readers = dependencies.getReaders();
        String names = InstanceEvaluationDataProvider.readerNames(readers);
        InstanceEvaluationDataProvider.PackageCheck check = new InstanceEvaluationDataProvider.PackageCheck(conditions, names);
        String construct = data.checkedPackageConditions(check);
        if (construct == null) {
            construct = Supported.find(conditions, readers);
            data.keepPackageCheck(check, construct);
            if (construct == null) return false;
        } else if (construct.isEmpty()) {
            return false;
        }
        if (data.firstPackageReport(type, key, names, construct)) {
            reportDiagnostic(new FeaturevisorDiagnostic()
                .level(FeaturevisorLogLevel.WARN)
                .code(Supported.CODE)
                .message(Supported.message(construct))
                .details(Supported.details(type, key, construct, data.getFeaturevisorVersion())), null);
        }
        return true;
    }

    /**
     * A package evaluation's failure, reported by the instance rather than the module that asked,
     * so every diagnostic subscriber gets it, that module's own included, as in JavaScript.
     */
    private void reportPackageError(String message, String type, String key, Throwable error) {
        Map<String, Object> details = new HashMap<>();
        details.put("type", type);
        details.put("key", key);
        reportDiagnostic(new FeaturevisorDiagnostic()
            .level(FeaturevisorLogLevel.ERROR)
            .code("evaluation_error")
            .message(message)
            .details(details)
            .originalError(error),
            null);
    }

    /** A package's conditions, answered in one dependency session of their own. */
    private boolean matchConditions(Object conditions, Map<String, Object> context,
            MatchConditionsOptions options, FeaturevisorModule module) {
        if (options == null) options = new MatchConditionsOptions();
        String type = options.getType() != null ? options.getType()
            : module != null && module.getName() != null ? module.getName() : "package";
        EvaluateOptions evaluateOptions = getEvaluationDependencies(context, null);
        if (!options.getReaders().isEmpty()) evaluateOptions.readers(options.getReaders());
        EvaluationSession session = evaluateOptions.getSession();
        // A session opens for this call, so feature and variable leaves read as dependencies of the entry.
        boolean ownsRoot = session.beginRoot(DependencyOf.ofEntry(type, options.getKey()));
        session.retainCallbackOptions(evaluateOptions);
        try {
            Object parsed = conditions instanceof String && Normalize.stringified((String) conditions)
                ? evaluateOptions.getInstanceEvaluationDataProvider().parseConditionsIfStringified(conditions)
                : conditions;
            if (packageConditionsUnsupported(parsed, evaluateOptions, type, options.getKey())) return false;
            boolean matched = Evaluate.conditionsAreMatched(parsed, evaluateOptions);
            session.throwIfFatal();
            return matched;
        } catch (Throwable error) {
            Evaluate.throwIfJvmFailure(error);
            reportPackageError("matchConditions failed", type, options.getKey(), error);
            return false;
        } finally {
            if (ownsRoot) session.endRoot();
        }
    }

    private void clearModuleDiagnosticSubscriptions(FeaturevisorModule module) {
        if (module == null) {
            return;
        }
        moduleDiagnosticSubscriptions.removeIf(item -> item.moduleId.equals(module.getId()));
    }

    private boolean shouldReport(FeaturevisorLogLevel diagnosticLevel, FeaturevisorLogLevel subscriptionLevel) {
        return getLogLevelIndex(diagnosticLevel) >= getLogLevelIndex(subscriptionLevel);
    }

    private boolean hasDiagnosticInterest(FeaturevisorLogLevel level) {
        if (FeaturevisorLogLevel.ERROR.equals(level)) {
            return true;
        }
        for (ModuleDiagnosticSubscription subscription : moduleDiagnosticSubscriptions) {
            if (shouldReport(level, subscription.logLevel)) {
                return true;
            }
        }
        return shouldReport(level, this.diagnostics.getLevel());
    }

    private int getLogLevelIndex(FeaturevisorLogLevel level) {
        if (level == null) {
            level = FeaturevisorLogLevel.INFO;
        }
        switch (level) {
            case DEBUG: return 0;
            case INFO: return 1;
            case WARN: return 2;
            case ERROR: return 3;
            case FATAL: return 4;
            default: return 1;
        }
    }

    private Map<String, Object> diagnosticDetails(FeaturevisorDiagnostic diagnostic) {
        Map<String, Object> details = new HashMap<>();
        details.put("code", diagnostic.getCode());
        if (diagnostic.getModule() != null) {
            details.put("module", diagnostic.getModule());
        }
        if (diagnostic.getModuleName() != null) {
            details.put("moduleName", diagnostic.getModuleName());
        }
        if (diagnostic.getOriginalError() != null) {
            details.put("originalError", diagnostic.getOriginalError());
        }
        if (diagnostic.getDetails() != null) {
            details.putAll(diagnostic.getDetails());
        }
        return details;
    }

    void reportDiagnostic(FeaturevisorDiagnostic diagnostic) {
        reportDiagnostic(diagnostic, null);
    }

    void reportDiagnostic(FeaturevisorDiagnostic diagnostic, FeaturevisorModule sourceModule) {
        if (diagnostic == null) {
            return;
        }
        if (diagnostic.getLevel() == null) {
            diagnostic.setLevel(FeaturevisorLogLevel.INFO);
        }

        if (sourceModule != null && sourceModule.getName() != null) {
            diagnostic.setModule(sourceModule.getName());
        }

        for (ModuleDiagnosticSubscription subscription : new ArrayList<>(moduleDiagnosticSubscriptions)) {
            if (sourceModule != null && sourceModule.getId().equals(subscription.moduleId)) {
                continue;
            }
            if (shouldReport(diagnostic.getLevel(), subscription.logLevel)) {
                try {
                    subscription.handler.handle(diagnostic);
                } catch (Throwable error) {
                    System.err.println("[Featurevisor] Diagnostic handler failed: " + error);
                }
            }
        }

        if (onDiagnostic != null) {
            if (shouldReport(diagnostic.getLevel(), this.diagnostics.getLevel())) {
                try {
                    onDiagnostic.handle(diagnostic);
                } catch (Throwable error) {
                    System.err.println("[Featurevisor] Diagnostic handler failed: " + error);
                }
            }
        } else if (shouldReport(diagnostic.getLevel(), this.diagnostics.getLevel())) {
            DiagnosticReporter.writeToConsole(diagnostic.getLevel(), diagnostic.getMessage(), diagnosticDetails(diagnostic));
        }

        if (FeaturevisorLogLevel.ERROR.equals(diagnostic.getLevel())) {
            this.emitter.trigger(FeaturevisorEventName.ERROR, new FeaturevisorEventDetails(Map.of("diagnostic", diagnostic)));
        }
    }

    /**
     * Set datafile, merging by default.
     * @return true when accepted, including unchanged content, or false when rejected or closed
     */
    public boolean setDatafile(DatafileContent datafile) {
        return setDatafile(datafile, false);
    }

    /**
     * Set datafile, optionally replacing the stored content.
     * @return true when accepted, including unchanged content, or false when rejected or closed
     */
    public boolean setDatafile(DatafileContent datafile, boolean replace) {
        if (this.closed) {
            return false;
        }
        FeaturevisorEventDetails details = null;
        List<Map<String, Object>> normalizationErrors = new ArrayList<>();
        // Only a datafile_set listener or an info diagnostic receiver reads the details, so
        // only then are they and the dependency closure worked out. Without them the new
        // provider keeps no index, and the next update that is read builds it again from the
        // datafile it has.
        boolean wantsDetails = emitter.hasListeners(FeaturevisorEventName.DATAFILE_SET)
            || hasDiagnosticInterest(FeaturevisorLogLevel.INFO);
        try {
            if (datafile == null) {
                throw new IllegalArgumentException("Datafile must be an object");
            }
            if (datafile.getSchemaVersion() == null || datafile.getRevision() == null ||
                datafile.getSegments() == null || datafile.getFeatures() == null) {
                throw new IllegalArgumentException("Invalid datafile");
            }
            DatafileContent incoming = Normalize.incoming(datafile, normalizationErrors);
            synchronized (stateLock) {
                if (closed) return false;
                DatafileContent nextDatafile = replace ? incoming : mergeDatafiles(this.evaluationData.getDatafile(), incoming);
                InstanceEvaluationDataProvider newInstanceEvaluationDataProvider = new InstanceEvaluationDataProvider(new InstanceEvaluationDataProvider.InstanceEvaluationDataProviderOptions()
                    .datafile(nextDatafile)
                    .diagnostics(this.diagnostics));

                if (wantsDetails) {
                    details = Events.getParamsForProviderSetEvent(
                        this.evaluationData, newInstanceEvaluationDataProvider, replace);
                }

                if (!replace) newInstanceEvaluationDataProvider.retainCaches(this.evaluationData, incoming);
                this.evaluationData = newInstanceEvaluationDataProvider;
                stateGeneration.incrementAndGet();
            }
        } catch (Exception e) {
            reportDiagnostic(new FeaturevisorDiagnostic()
                .level(FeaturevisorLogLevel.ERROR)
                .code("invalid_datafile")
                .message("Could not parse datafile")
                .originalError(e), null);
            return false;
        }
        this.evaluationData.reportErrors(normalizationErrors);
        if (details != null) {
            reportDiagnostic(new FeaturevisorDiagnostic()
                .level(FeaturevisorLogLevel.INFO)
                .code("datafile_set")
                .message("Datafile set")
                .details(details), null);
            this.emitter.trigger(FeaturevisorEventName.DATAFILE_SET, details);
        }
        return true;
    }

    /**
     * Set datafile from string, merging by default.
     * @return true when accepted, including unchanged content, or false when rejected or closed
     */
    public boolean setDatafile(String datafileString) {
        return setDatafile(datafileString, false);
    }

    /**
     * Set datafile from string, optionally replacing the stored content.
     * @return true when accepted, including unchanged content, or false when rejected or closed
     */
    public boolean setDatafile(String datafileString, boolean replace) {
        if (this.closed) {
            return false;
        }
        DatafileContent datafile;
        try {
            datafile = DatafileContent.fromJson(datafileString);
        } catch (Exception e) {
            reportDiagnostic(new FeaturevisorDiagnostic()
                .level(FeaturevisorLogLevel.ERROR)
                .code("invalid_datafile")
                .message("Could not parse datafile")
                .originalError(e), null);
            return false;
        }
        return setDatafile(datafile, replace);
    }

    private DatafileContent mergeDatafiles(DatafileContent previous, DatafileContent incoming) {
        if (previous == null) {
            previous = emptyDatafile;
        }
        if (incoming == null) {
            incoming = emptyDatafile;
        }

        DatafileContent merged = new DatafileContent();
        merged.setSchemaVersion(incoming.getSchemaVersion());
        merged.setRevision(incoming.getRevision());
        merged.setFeaturevisorVersion(incoming.getFeaturevisorVersion());

        Map<String, Segment> segments = new HashMap<>();
        if (previous.getSegments() != null) {
            segments.putAll(previous.getSegments());
        }
        if (incoming.getSegments() != null) {
            segments.putAll(incoming.getSegments());
        }
        merged.setSegments(segments);

        Map<String, Feature> features = new HashMap<>();
        if (previous.getFeatures() != null) {
            features.putAll(previous.getFeatures());
        }
        if (incoming.getFeatures() != null) {
            features.putAll(incoming.getFeatures());
        }
        merged.setFeatures(features);

        Map<String, GlobalVariable> variables = new HashMap<>();
        if (previous.getVariables() != null) { variables.putAll(previous.getVariables()); }
        if (incoming.getVariables() != null) { variables.putAll(incoming.getVariables()); }
        merged.setVariables(variables);

        // Sections merge by entry, as segments do. A top level value that is not an
        // object is carried and replaced whole.
        Map<String, Object> others = new java.util.LinkedHashMap<>(previous.getOthers());
        for (Map.Entry<String, Object> entry : incoming.getOthers().entrySet()) {
            Map<String, Object> current = DatafileContent.asSection(others.get(entry.getKey()));
            Map<String, Object> next = DatafileContent.asSection(entry.getValue());
            if (current != null && next != null) {
                Map<String, Object> section = new java.util.LinkedHashMap<>(current);
                section.putAll(next);
                others.put(entry.getKey(), section);
            } else {
                others.put(entry.getKey(), entry.getValue());
            }
        }
        merged.replaceOthers(others);

        return merged;
    }

    /**
     * Set sticky features
     */
    public void setStickyFeatures(Map<String, Object> sticky) {
        setStickyFeatures(sticky, false);
    }

    public void setStickyFeatures(Map<String, Object> sticky, boolean replace) {
        FeaturevisorEventDetails params;
        synchronized (stateLock) {
            Map<String, Object> previous = this.stickyFeatures;
            Map<String, Object> next = new HashMap<>();
            if (!replace && previous != null) next.putAll(previous);
            next.putAll(sticky);
            this.stickyFeatures = next;
            stateGeneration.incrementAndGet();
            params = Events.getParamsForStickyFeaturesSetEvent(previous, next, replace);
        }
        reportDiagnostic(new FeaturevisorDiagnostic().level(FeaturevisorLogLevel.INFO)
            .code("sticky_features_set").message("Sticky features set").details(params), null);
        this.emitter.trigger(FeaturevisorEventName.STICKY_FEATURES_SET, params);
    }

    public void setStickyVariables(Map<String, Object> sticky, boolean replace) {
        FeaturevisorEventDetails params;
        synchronized (stateLock) {
            Map<String, Object> previous = this.stickyVariables;
            Map<String, Object> next = new HashMap<>();
            if (!replace && previous != null) next.putAll(previous);
            next.putAll(sticky);
            this.stickyVariables = next;
            stateGeneration.incrementAndGet();
            params = Events.getParamsForStickyVariablesSetEvent(previous, next, replace);
        }
        reportDiagnostic(new FeaturevisorDiagnostic().level(FeaturevisorLogLevel.INFO)
            .code("sticky_variables_set").message("Sticky variables set").details(params), null);
        this.emitter.trigger(FeaturevisorEventName.STICKY_VARIABLES_SET, params);
    }
    public void setStickyVariables(Map<String, Object> sticky) { setStickyVariables(sticky, false); }

    /**
     * Get revision
     */
    public String getRevision() {
        return this.evaluationData.getRevision();
    }

    public String getSchemaVersion() {
        return this.evaluationData.getSchemaVersion();
    }

    public Segment getSegment(String segmentKey) {
        return this.evaluationData.getSegment(segmentKey);
    }

    public List<String> getFeatureKeys() {
        return this.evaluationData.getFeatureKeys();
    }

    public List<String> getVariableKeys(String featureKey) {
        return this.evaluationData.getVariableKeys(featureKey);
    }
    public List<String> getVariableKeys() { return this.evaluationData.getGlobalVariableKeys(); }

    public boolean hasVariations(String featureKey) {
        return this.evaluationData.hasVariations(featureKey);
    }

    /**
     * Get feature
     */
    public Feature getFeature(String featureKey) {
        return this.evaluationData.getFeature(featureKey);
    }

    /**
     * Add module
     */
    public Runnable addModule(FeaturevisorModule module) {
        return this.modulesManager.add(module);
    }

    public void removeModule(String name) {
        this.modulesManager.remove(name);
    }

    /**
     * Subscribe to event
     */
    public FeaturevisorUnsubscribe on(FeaturevisorEventName eventName, FeaturevisorEventHandler callback) {
        return this.emitter.on(eventName, callback);
    }

    /**
     * Close instance
     */
    public void close() {
        synchronized (stateLock) {
            if (this.closed) return;
            this.closed = true;
        }
        this.modulesManager.closeAll();
        this.moduleDiagnosticSubscriptions.clear();
        this.emitter.clearAll();
        this.evaluationData.clearCaches();
    }

    /**
     * Context
     */
    public void setContext(Map<String, Object> context) {
        setContext(context, false);
    }

    public void setContext(Map<String, Object> context, boolean replace) {
        FeaturevisorEventDetails eventDetails = new FeaturevisorEventDetails();
        // Only a listener or a debug diagnostic receiver reads the changed keys, so
        // only then are they worked out.
        boolean wantsKeys = emitter.hasListeners(FeaturevisorEventName.CONTEXT_SET)
            || hasDiagnosticInterest(FeaturevisorLogLevel.DEBUG);
        synchronized (stateLock) {
            Map<String, Object> previous = this.context;
            Map<String, Object> next = replace ? new HashMap<>() : new HashMap<>(this.context);
            next.putAll(context);
            this.context = next;
            stateGeneration.incrementAndGet();
            eventDetails.put("context", next);
            eventDetails.put("replaced", replace);
            if (wantsKeys) {
                eventDetails.put("keys", ContextKeys.changed(previous, next, replace ? null : context));
            }
        }

        this.emitter.trigger(FeaturevisorEventName.CONTEXT_SET, eventDetails);
        reportDiagnostic(new FeaturevisorDiagnostic()
            .level(FeaturevisorLogLevel.DEBUG)
            .code("context_set")
            .message(replace ? "Context replaced" : "Context updated")
            .details(eventDetails), null);
    }

    public Map<String, Object> getContext(Map<String, Object> context) {
        if (context != null && !context.isEmpty()) {
            Map<String, Object> mergedContext = new HashMap<>(this.context);
            mergedContext.putAll(context);
            return mergedContext;
        }
        return new HashMap<>(this.context);
    }

    public Map<String, Object> getContext() {
        return new HashMap<>(this.context);
    }

    /**
     * Spawn child instance
     */
    public ChildInstance spawn(Map<String, Object> context, SpawnOptions options) {
        if (context == null) {
            context = new HashMap<>();
        }
        if (options == null) {
            options = new SpawnOptions();
        }

        return new ChildInstance(this, getContext(context), options.getStickyFeatures(), options.getStickyVariables());
    }

    public ChildInstance spawn(Map<String, Object> context) {
        return spawn(context, null);
    }

    public ChildInstance spawn() {
        return spawn(null, null);
    }

    /**
     * Flag
     */
    private EvaluateOptions getEvaluationDependencies(Map<String, Object> context, OverrideOptions options) {
        if (options == null) {
            options = new OverrideOptions();
        }

        synchronized (stateLock) {
            Map<String, Object> mergedStickyFeatures = options.getInternalStickyFeatures() != null ? options.getInternalStickyFeatures() : this.stickyFeatures;
            Map<String, Object> mergedStickyVariables = options.getInternalStickyVariables() != null ? options.getInternalStickyVariables() : this.stickyVariables;

            EvaluateOptions.StickySource source = options.getInternalStickySource() != null
                ? options.getInternalStickySource()
                : this::readStickyState;
            EvaluateOptions result = new EvaluateOptions()
                .context(getContext(context))
                .diagnostics(this.diagnostics)
                .modulesManager(this.modulesManager)
                .evaluationData(this.evaluationData)
                .stickyFeatures(mergedStickyFeatures)
                .stickyVariables(mergedStickyVariables)
                .defaultVariationValue(options.getDefaultVariationValue())
                .defaultVariableValue(options.getDefaultVariableValue(), options.hasDefaultVariableValue())
                .bulk(options.bulk);
            result.setDataSource(() -> this.evaluationData);
            result.setStickySource(source,
                options.getInternalStickySource() != null || options.getInternalStickyFeatures() == null,
                options.getInternalStickySource() != null || options.getInternalStickyVariables() == null);
            return result;
        }
    }

    private EvaluateOptions.StickyState readStickyState() {
        synchronized (stateLock) {
            return new EvaluateOptions.StickyState(stickyFeatures, stickyVariables, Long.toString(stateGeneration.get()));
        }
    }

    String getStateGeneration() { return Long.toString(stateGeneration.get()); }

    public Evaluation evaluateFlag(String featureKey, Map<String, Object> context, OverrideOptions options) {
        EvaluateOptions evaluateOptions = getEvaluationDependencies(context, options)
            .type(Evaluation.TYPE_FLAG)
            .featureKey(featureKey);

        return Evaluate.evaluateWithModules(evaluateOptions);
    }

    public Evaluation evaluateFlag(String featureKey, Map<String, Object> context) {
        return evaluateFlag(featureKey, context, null);
    }

    public Evaluation evaluateFlag(String featureKey) {
        return evaluateFlag(featureKey, null, null);
    }

    public boolean isEnabled(String featureKey, Map<String, Object> context, OverrideOptions options) {
        try {
            Evaluation evaluation = evaluateFlag(featureKey, context, options);
            return Boolean.TRUE.equals(evaluation.getEnabled());
        } catch (Exception e) {
            this.diagnostics.error("isEnabled", Map.of("featureKey", featureKey, "error", String.valueOf(e.getMessage())));
            return false;
        }
    }

    public boolean isEnabled(String featureKey, Map<String, Object> context) {
        return isEnabled(featureKey, context, null);
    }

    public boolean isEnabled(String featureKey) {
        return isEnabled(featureKey, null, null);
    }

    /**
     * Variation
     */
    public Evaluation evaluateVariation(String featureKey, Map<String, Object> context, OverrideOptions options) {
        EvaluateOptions evaluateOptions = getEvaluationDependencies(context, options)
            .type(Evaluation.TYPE_VARIATION)
            .featureKey(featureKey);

        return Evaluate.evaluateWithModules(evaluateOptions);
    }

    public Evaluation evaluateVariation(String featureKey, Map<String, Object> context) {
        return evaluateVariation(featureKey, context, null);
    }

    public Evaluation evaluateVariation(String featureKey) {
        return evaluateVariation(featureKey, null, null);
    }

    public String getVariation(String featureKey, Map<String, Object> context, OverrideOptions options) {
        try {
            Evaluation evaluation = evaluateVariation(featureKey, context, options);

            if (evaluation.getVariationValue() != null) {
                return evaluation.getVariationValue();
            }

            if (evaluation.getVariation() != null) {
                return evaluation.getVariation().getValue();
            }

            return null;
        } catch (Exception e) {
            this.diagnostics.error("getVariation", Map.of("featureKey", featureKey, "error", String.valueOf(e.getMessage())));
            return options != null ? options.getDefaultVariationValue() : null;
        }
    }

    public String getVariation(String featureKey, Map<String, Object> context) {
        return getVariation(featureKey, context, null);
    }

    public String getVariation(String featureKey) {
        return getVariation(featureKey, null, null);
    }

    /**
     * Variable
     */
    public Evaluation evaluateVariable(String featureKey, String variableKey, Map<String, Object> context, OverrideOptions options) {
        EvaluateOptions evaluateOptions = getEvaluationDependencies(context, options)
            .type(Evaluation.TYPE_VARIABLE)
            .featureKey(featureKey)
            .variableKey(variableKey);

        return Evaluate.evaluateWithModules(evaluateOptions);
    }

    public Evaluation evaluateVariable(String featureKey, String variableKey, Map<String, Object> context) {
        return evaluateVariable(featureKey, variableKey, context, null);
    }

    public Evaluation evaluateVariable(String featureKey, String variableKey) {
        return evaluateVariable(featureKey, variableKey, null, null);
    }

    public Evaluation evaluateVariable(String variableKey, Map<String, Object> context, OverrideOptions options) {
        return Evaluate.evaluateWithModules(getEvaluationDependencies(context, options)
            .type(Evaluation.TYPE_VARIABLE).featureKey(null).variableKey(variableKey).globalVariable(true));
    }
    public Evaluation evaluateVariable(String variableKey, Map<String, Object> context) { return evaluateVariable(variableKey, context, null); }
    public Evaluation evaluateVariable(String variableKey) { return evaluateVariable(variableKey, (Map<String, Object>) null, null); }

    public Object getVariable(String variableKey, Map<String, Object> context, OverrideOptions options) {
        Evaluation evaluation = evaluateVariable(variableKey, context, options);
        Object value = Evaluate.normalizeGetterValue(evaluation, this.diagnostics);
        return value;
    }
    public Object getVariable(String variableKey, Map<String, Object> context) { return getVariable(variableKey, context, null); }
    public Object getVariable(String variableKey) { return getVariable(variableKey, (Map<String, Object>) null, null); }
    public Boolean getVariableBoolean(String key, Map<String, Object> context, OverrideOptions options) { return Helpers.getValueByType(getVariable(key, context, options), "boolean"); }
    public Boolean getVariableBoolean(String key) { return getVariableBoolean(key, (Map<String, Object>) null, null); }
    public String getVariableString(String key, Map<String, Object> context, OverrideOptions options) { return Helpers.getValueByType(getVariable(key, context, options), "string"); }
    public String getVariableString(String key) { return getVariableString(key, (Map<String, Object>) null, null); }
    public Integer getVariableInteger(String key, Map<String, Object> context, OverrideOptions options) { return (Integer) Helpers.getValueByType(getVariable(key, context, options), "integer"); }
    public Integer getVariableInteger(String key) { return getVariableInteger(key, (Map<String, Object>) null, null); }
    public Double getVariableDouble(String key, Map<String, Object> context, OverrideOptions options) { return (Double) Helpers.getValueByType(getVariable(key, context, options), "double"); }
    public Double getVariableDouble(String key) { return getVariableDouble(key, (Map<String, Object>) null, null); }
    @SuppressWarnings("unchecked") public <T> List<T> getVariableArray(String key, Map<String, Object> context, OverrideOptions options) { return Helpers.getValueByType(getVariable(key, context, options), "array"); }
    public <T> List<T> getVariableArray(String key) { return getVariableArray(key, (Map<String, Object>) null, (OverrideOptions) null); }
    @SuppressWarnings("unchecked") public <T> T getVariableObject(String key, Map<String, Object> context, OverrideOptions options) { return Helpers.getValueByType(getVariable(key, context, options), "object"); }
    public <T> T getVariableObject(String key) { return getVariableObject(key, (Map<String, Object>) null, (OverrideOptions) null); }
    @SuppressWarnings("unchecked") public <T> T getVariableJSON(String key, Map<String, Object> context, OverrideOptions options) { return Helpers.getValueByType(getVariable(key, context, options), "json"); }
    public <T> T getVariableJSON(String key) { return getVariableJSON(key, (Map<String, Object>) null, (OverrideOptions) null); }

    public Object getVariable(String featureKey, String variableKey, Map<String, Object> context, OverrideOptions options) {
        try {
            Evaluation evaluation = evaluateVariable(featureKey, variableKey, context, options);

            if (evaluation.hasVariableValue()) return Evaluate.normalizeGetterValue(evaluation, this.diagnostics);

            return null;
        } catch (Exception e) {
            this.diagnostics.error("getVariable", Map.of("featureKey", featureKey, "variableKey", variableKey, "error", String.valueOf(e.getMessage())));
            return options != null && options.hasDefaultVariableValue() ? options.getDefaultVariableValue() : null;
        }
    }

    public Object getVariable(String featureKey, String variableKey, Map<String, Object> context) {
        return getVariable(featureKey, variableKey, context, null);
    }

    public Object getVariable(String featureKey, String variableKey) {
        return getVariable(featureKey, variableKey, null, null);
    }

    public Boolean getVariableBoolean(String featureKey, String variableKey, Map<String, Object> context, OverrideOptions options) {
        Object variableValue = getVariable(featureKey, variableKey, context, options);
        return Helpers.getValueByType(variableValue, "boolean");
    }

    public Boolean getVariableBoolean(String featureKey, String variableKey, Map<String, Object> context) {
        return getVariableBoolean(featureKey, variableKey, context, null);
    }

    public Boolean getVariableBoolean(String featureKey, String variableKey) {
        return getVariableBoolean(featureKey, variableKey, null, null);
    }

    public String getVariableString(String featureKey, String variableKey, Map<String, Object> context, OverrideOptions options) {
        Object variableValue = getVariable(featureKey, variableKey, context, options);
        return Helpers.getValueByType(variableValue, "string");
    }

    public String getVariableString(String featureKey, String variableKey, Map<String, Object> context) {
        return getVariableString(featureKey, variableKey, context, null);
    }

    public String getVariableString(String featureKey, String variableKey) {
        return getVariableString(featureKey, variableKey, null, null);
    }

    public Integer getVariableInteger(String featureKey, String variableKey, Map<String, Object> context, OverrideOptions options) {
        Object variableValue = getVariable(featureKey, variableKey, context, options);
        return (Integer) Helpers.getValueByType(variableValue, "integer");
    }

    public Integer getVariableInteger(String featureKey, String variableKey, Map<String, Object> context) {
        return getVariableInteger(featureKey, variableKey, context, null);
    }

    public Integer getVariableInteger(String featureKey, String variableKey) {
        return getVariableInteger(featureKey, variableKey, null, null);
    }

    public Double getVariableDouble(String featureKey, String variableKey, Map<String, Object> context, OverrideOptions options) {
        Object variableValue = getVariable(featureKey, variableKey, context, options);
        return (Double) Helpers.getValueByType(variableValue, "double");
    }

    public Double getVariableDouble(String featureKey, String variableKey, Map<String, Object> context) {
        return getVariableDouble(featureKey, variableKey, context, null);
    }

    public Double getVariableDouble(String featureKey, String variableKey) {
        return getVariableDouble(featureKey, variableKey, null, null);
    }

    @SuppressWarnings("unchecked")
    public List<String> getVariableArray(String featureKey, String variableKey, Map<String, Object> context, OverrideOptions options) {
        Object variableValue = getVariable(featureKey, variableKey, context, options);
        return Helpers.getValueByType(variableValue, "array");
    }

    public List<String> getVariableArray(String featureKey, String variableKey, Map<String, Object> context) {
        return getVariableArray(featureKey, variableKey, context, (OverrideOptions) null);
    }

    public List<String> getVariableArray(String featureKey, String variableKey) {
        return getVariableArray(featureKey, variableKey, null, (OverrideOptions) null);
    }

    @SuppressWarnings("unchecked")
    public <T> T getVariableObject(String featureKey, String variableKey, Map<String, Object> context, OverrideOptions options) {
        Object variableValue = getVariable(featureKey, variableKey, context, options);
        return Helpers.getValueByType(variableValue, "object");
    }

    public <T> T getVariableObject(String featureKey, String variableKey, Map<String, Object> context) {
        return getVariableObject(featureKey, variableKey, context, (OverrideOptions) null);
    }

    public <T> T getVariableObject(String featureKey, String variableKey) {
        return getVariableObject(featureKey, variableKey, null, (OverrideOptions) null);
    }

    @SuppressWarnings("unchecked")
    public <T> T getVariableJSON(String featureKey, String variableKey, Map<String, Object> context, OverrideOptions options) {
        Object variableValue = getVariable(featureKey, variableKey, context, options);
        return Helpers.getValueByType(variableValue, "json");
    }

    public <T> T getVariableJSON(String featureKey, String variableKey, Map<String, Object> context) {
        return getVariableJSON(featureKey, variableKey, context, null);
    }

    public <T> T getVariableJSON(String featureKey, String variableKey) {
        return getVariableJSON(featureKey, variableKey, null, null);
    }

    public JsonNode getVariableJSONNode(String featureKey, String variableKey, Map<String, Object> context, OverrideOptions options) {
        Object variableValue = getVariable(featureKey, variableKey, context, options);
        if (variableValue == null) {
            return null;
        }

        if (variableValue instanceof JsonNode) {
            return (JsonNode) variableValue;
        }

        return OBJECT_MAPPER.valueToTree(variableValue);
    }

    public JsonNode getVariableJSONNode(String featureKey, String variableKey, Map<String, Object> context) {
        return getVariableJSONNode(featureKey, variableKey, context, null);
    }

    public JsonNode getVariableJSONNode(String featureKey, String variableKey) {
        return getVariableJSONNode(featureKey, variableKey, null, null);
    }

    public <T> List<T> getVariableArray(
        String featureKey,
        String variableKey,
        Map<String, Object> context,
        OverrideOptions options,
        Class<T> itemType
    ) {
        Object variableValue = getVariable(featureKey, variableKey, context, options);
        Object arrayValue = Helpers.getValueByType(variableValue, "array");
        if (arrayValue == null) {
            return null;
        }

        try {
            return OBJECT_MAPPER.convertValue(
                arrayValue,
                OBJECT_MAPPER.getTypeFactory().constructCollectionType(List.class, itemType)
            );
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public <T> List<T> getVariableArray(
        String featureKey,
        String variableKey,
        Map<String, Object> context,
        Class<T> itemType
    ) {
        return getVariableArray(featureKey, variableKey, context, null, itemType);
    }

    public <T> List<T> getVariableArray(String featureKey, String variableKey, Class<T> itemType) {
        return getVariableArray(featureKey, variableKey, null, null, itemType);
    }

    public <T> T getVariableArray(
        String featureKey,
        String variableKey,
        Map<String, Object> context,
        OverrideOptions options,
        TypeReference<T> typeRef
    ) {
        Object variableValue = getVariable(featureKey, variableKey, context, options);
        Object arrayValue = Helpers.getValueByType(variableValue, "array");
        if (arrayValue == null) {
            return null;
        }

        try {
            return OBJECT_MAPPER.convertValue(arrayValue, typeRef);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public <T> T getVariableArray(
        String featureKey,
        String variableKey,
        Map<String, Object> context,
        TypeReference<T> typeRef
    ) {
        return getVariableArray(featureKey, variableKey, context, null, typeRef);
    }

    public <T> T getVariableArray(String featureKey, String variableKey, TypeReference<T> typeRef) {
        return getVariableArray(featureKey, variableKey, null, null, typeRef);
    }

    public <T> T getVariableObject(
        String featureKey,
        String variableKey,
        Map<String, Object> context,
        OverrideOptions options,
        Class<T> type
    ) {
        Object variableValue = getVariable(featureKey, variableKey, context, options);
        Object objectValue = Helpers.getValueByType(variableValue, "object");
        if (objectValue == null) {
            return null;
        }

        try {
            return OBJECT_MAPPER.convertValue(objectValue, type);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public <T> T getVariableObject(
        String featureKey,
        String variableKey,
        Map<String, Object> context,
        Class<T> type
    ) {
        return getVariableObject(featureKey, variableKey, context, null, type);
    }

    public <T> T getVariableObject(String featureKey, String variableKey, Class<T> type) {
        return getVariableObject(featureKey, variableKey, null, null, type);
    }

    public <T> T getVariableObject(
        String featureKey,
        String variableKey,
        Map<String, Object> context,
        OverrideOptions options,
        TypeReference<T> typeRef
    ) {
        Object variableValue = getVariable(featureKey, variableKey, context, options);
        Object objectValue = Helpers.getValueByType(variableValue, "object");
        if (objectValue == null) {
            return null;
        }

        try {
            return OBJECT_MAPPER.convertValue(objectValue, typeRef);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public <T> T getVariableObject(
        String featureKey,
        String variableKey,
        Map<String, Object> context,
        TypeReference<T> typeRef
    ) {
        return getVariableObject(featureKey, variableKey, context, null, typeRef);
    }

    public <T> T getVariableObject(String featureKey, String variableKey, TypeReference<T> typeRef) {
        return getVariableObject(featureKey, variableKey, null, null, typeRef);
    }

    /**
     * Get all evaluations
     */
    public EvaluatedFeatures getFeatureEvaluations(Map<String, Object> context, List<String> featureKeys, OverrideOptions options) {
        if (context == null) {
            context = new HashMap<>();
        }
        if (featureKeys == null) {
            featureKeys = new ArrayList<>();
        }
        if (options == null) {
            options = new OverrideOptions();
        }

        Map<String, EvaluatedFeature> result = new HashMap<>();

        // The reads made for the result are the bulk getter's own, which observers see as bulk.
        OverrideOptions read = options.forBulk();
        OverrideOptions opts = new OverrideOptions()
            .defaultVariationValue(options.getDefaultVariationValue());
        if (options.hasDefaultVariableValue()) {
            opts.defaultVariableValue(options.getDefaultVariableValue());
        }
        opts.setInternalStickyFeatures(options.getInternalStickyFeatures());
        opts.setInternalStickyVariables(options.getInternalStickyVariables());
        opts.bulk = true;

        List<String> keys = featureKeys.isEmpty() ? this.evaluationData.getFeatureKeys() : featureKeys;
        for (String featureKey : keys) {
            // isEnabled
            Evaluation flagEvaluation = evaluateFlag(featureKey, context, read);

            EvaluatedFeature evaluatedFeature = new EvaluatedFeature();
            evaluatedFeature.setEnabled(Boolean.TRUE.equals(flagEvaluation.getEnabled()));

            // variation
            if (this.evaluationData.hasVariations(featureKey)) {
                Object variation = getVariation(featureKey, context, opts);
                if (variation != null) {
                    evaluatedFeature.setVariation(variation.toString());
                }
            }

            // variables
            List<String> variableKeys = this.evaluationData.getVariableKeys(featureKey);
            if (!variableKeys.isEmpty()) {
                Map<String, Object> variables = new HashMap<>();

                for (String variableKey : variableKeys) {
                    variables.put(variableKey, getVariable(featureKey, variableKey, context, opts));
                }

                evaluatedFeature.setVariables(variables);
            }

            result.put(featureKey, evaluatedFeature);
        }

        return EvaluatedFeatures.of(result);
    }

    public EvaluatedFeatures getFeatureEvaluations(Map<String, Object> context, List<String> featureKeys) {
        return getFeatureEvaluations(context, featureKeys, null);
    }

    public EvaluatedFeatures getFeatureEvaluations(Map<String, Object> context) {
        return getFeatureEvaluations(context, null, null);
    }

    public EvaluatedFeatures getFeatureEvaluations() {
        return getFeatureEvaluations(null, null, null);
    }

    public Map<String, Object> getVariableEvaluations(Map<String, Object> context, List<String> variableKeys, OverrideOptions options) {
        Map<String, Object> result = new HashMap<>();
        // The reads made for the result are the bulk getter's own, which observers see as bulk.
        OverrideOptions read = (options != null ? options : new OverrideOptions()).forBulk();
        List<String> keys = variableKeys == null || variableKeys.isEmpty() ? evaluationData.getGlobalVariableKeys() : variableKeys;
        for (String key : keys) result.put(key, getVariable(key, context, read));
        return result;
    }
    public Map<String, Object> getVariableEvaluations() { return getVariableEvaluations(null, null, null); }
}

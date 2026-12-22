package com.featurevisor.sdk;

import java.util.ArrayList;
import java.util.List;

final class ModulesManager {
    private static final FeaturevisorModule[] NONE = new FeaturevisorModule[0];

    /**
     * The modules, the ones among them that observe, and the revision of the modules, published
     * together as one value, so another thread sees all of one membership or all of the next.
     * The observers are rebuilt whenever the modules or their observers change, so an evaluation
     * with no observer checks one length.
     */
    private static final class Membership {
        static final Membership EMPTY = new Membership(List.of(), NONE, 0);

        final List<FeaturevisorModule> modules;
        final FeaturevisorModule[] observers;
        /** Changes whenever a module is added or removed, and not when an observer is set. */
        final long revision;

        Membership(List<FeaturevisorModule> modules, FeaturevisorModule[] observers, long revision) {
            this.modules = modules;
            this.observers = observers;
            this.revision = revision;
        }

        static Membership of(List<FeaturevisorModule> modules, long revision) {
            List<FeaturevisorModule> observing = new ArrayList<>();
            for (FeaturevisorModule module : modules) {
                if (module.getObserveEvaluation() != null) observing.add(module);
            }
            return new Membership(List.copyOf(modules), observing.isEmpty() ? NONE : observing.toArray(NONE), revision);
        }
    }

    private volatile Membership membership = Membership.EMPTY;
    /** Serializes every change to the membership, so names are checked with the change they allow. */
    private final Object lock = new Object();
    /**
     * Names of modules whose setup is running, held from the name's check until setup returns
     * or fails, so a module of the name added meanwhile, by that setup, a diagnostic handler or
     * another thread, is refused before its own setup runs. Guarded by {@link #lock}.
     */
    private final java.util.Set<String> namesInSetup = new java.util.HashSet<>();
    private final FeaturevisorDiagnosticReporter diagnosticReporter;
    private final FeaturevisorModuleApiFactory moduleApiFactory;
    private final java.util.function.Consumer<FeaturevisorModule> clearModuleDiagnosticSubscriptions;
    /** The instance's current datafile, which remembers the observers that failed during its revision. */
    private final java.util.function.Supplier<InstanceEvaluationDataProvider> datafile;

    static class ModulesManagerOptions {
        private List<FeaturevisorModule> modules;
        private FeaturevisorDiagnosticReporter diagnosticReporter;
        private FeaturevisorModuleApiFactory moduleApiFactory;
        private java.util.function.Consumer<FeaturevisorModule> clearModuleDiagnosticSubscriptions;
        private java.util.function.Supplier<InstanceEvaluationDataProvider> datafile;

        public ModulesManagerOptions datafile(java.util.function.Supplier<InstanceEvaluationDataProvider> datafile) {
            this.datafile = datafile;
            return this;
        }

        public ModulesManagerOptions modules(List<FeaturevisorModule> modules) {
            this.modules = modules;
            return this;
        }

        public ModulesManagerOptions diagnosticReporter(FeaturevisorDiagnosticReporter diagnosticReporter) {
            this.diagnosticReporter = diagnosticReporter;
            return this;
        }

        public ModulesManagerOptions moduleApiFactory(FeaturevisorModuleApiFactory moduleApiFactory) {
            this.moduleApiFactory = moduleApiFactory;
            return this;
        }

        public ModulesManagerOptions clearModuleDiagnosticSubscriptions(java.util.function.Consumer<FeaturevisorModule> clearModuleDiagnosticSubscriptions) {
            this.clearModuleDiagnosticSubscriptions = clearModuleDiagnosticSubscriptions;
            return this;
        }

        public List<FeaturevisorModule> getModules() { return modules; }
        public FeaturevisorDiagnosticReporter getDiagnosticReporter() { return diagnosticReporter; }
        public FeaturevisorModuleApiFactory getModuleApiFactory() { return moduleApiFactory; }
        public java.util.function.Consumer<FeaturevisorModule> getClearModuleDiagnosticSubscriptions() { return clearModuleDiagnosticSubscriptions; }
    }

    public ModulesManager(ModulesManagerOptions options) {
        this.diagnosticReporter = options.getDiagnosticReporter();
        this.moduleApiFactory = options.getModuleApiFactory();
        this.clearModuleDiagnosticSubscriptions = options.getClearModuleDiagnosticSubscriptions();
        this.datafile = options.datafile;

        if (options.getModules() != null) {
            for (FeaturevisorModule module : options.getModules()) {
                add(module);
            }
        }
    }

    public Runnable add(FeaturevisorModule module) {
        if (module == null) {
            return null;
        }

        String name = module.getName();
        boolean named = name != null && !name.isBlank();
        boolean taken = false;
        synchronized (lock) {
            if (named) {
                taken = namesInSetup.contains(name) || nameTaken(membership, name);
                if (!taken) namesInSetup.add(name);
            }
        }
        if (taken) {
            reportDuplicate(name);
            return null;
        }

        if (module.getSetup() != null && moduleApiFactory != null) {
            try {
                module.getSetup().accept(moduleApiFactory.create(module));
            } catch (Throwable error) {
                releaseName(name);
                if (clearModuleDiagnosticSubscriptions != null) {
                    clearModuleDiagnosticSubscriptions.accept(module);
                }
                report(new FeaturevisorDiagnostic()
                    .level(FeaturevisorLogLevel.ERROR)
                    .code("module_setup_error")
                    .message("Module setup failed")
                    .moduleName(module.getName())
                    .originalError(error), null);
                closeModule(module);
                return null;
            }
        }

        synchronized (lock) {
            // The name was held since its check, so nothing has taken it meanwhile.
            if (named) namesInSetup.remove(name);
            Membership current = membership;
            List<FeaturevisorModule> modules = new ArrayList<>(current.modules);
            modules.add(module);
            module.joined(this);
            membership = Membership.of(modules, current.revision + 1);
        }
        return () -> remove(module);
    }

    private void releaseName(String name) {
        if (name == null || name.isBlank()) return;
        synchronized (lock) {
            namesInSetup.remove(name);
        }
    }

    private static boolean nameTaken(Membership current, String name) {
        if (name == null || name.isBlank()) return false;
        for (FeaturevisorModule existing : current.modules) {
            if (name.equals(existing.getName())) return true;
        }
        return false;
    }

    private void reportDuplicate(String name) {
        report(new FeaturevisorDiagnostic()
            .level(FeaturevisorLogLevel.ERROR)
            .code("duplicate_module")
            .message("Duplicate module name")
            .moduleName(name), null);
    }

    public void remove(String name) {
        if (name == null) {
            return;
        }
        for (FeaturevisorModule module : membership.modules) {
            if (name.equals(module.getName())) {
                remove(module);
            }
        }
    }

    public void remove(FeaturevisorModule module) {
        if (module == null) {
            return;
        }
        boolean removed = false;
        synchronized (lock) {
            Membership current = membership;
            if (current.modules.contains(module)) {
                List<FeaturevisorModule> modules = new ArrayList<>(current.modules);
                modules.remove(module);
                module.left(this);
                membership = Membership.of(modules, current.revision + 1);
                removed = true;
            }
        }
        if (removed) {
            if (clearModuleDiagnosticSubscriptions != null) {
                clearModuleDiagnosticSubscriptions.accept(module);
            }
            closeModule(module);
        }
    }

    public List<FeaturevisorModule> getAll() {
        return new ArrayList<>(membership.modules);
    }

    /** Whether any module has a {@code beforeEvaluation} hook now, so an evaluation with none passes the phase over. */
    boolean hasBeforeHooks() {
        for (FeaturevisorModule module : membership.modules) if (module.getBeforeEvaluation() != null) return true;
        return false;
    }

    /** Whether any module has an {@code afterEvaluation} hook now. */
    boolean hasAfterHooks() {
        for (FeaturevisorModule module : membership.modules) if (module.getAfterEvaluation() != null) return true;
        return false;
    }

    /** The modules as they are now, which a phase iterates whatever changes meanwhile. */
    List<FeaturevisorModule> phaseModules() { return membership.modules; }

    long getRevision() { return membership.revision; }

    /**
     * Rebuilds the observers from the modules as they are now, when a module's observer changes.
     * Serialized with every other change, so the last rebuild reads every change made before it.
     */
    void refreshObservers() {
        synchronized (lock) {
            Membership current = membership;
            membership = Membership.of(current.modules, current.revision);
        }
    }

    /** Whether any module observes, the one check an evaluation makes when none does. */
    boolean observes() { return membership.observers.length != 0; }

    /**
     * Hands an evaluation the caller gets to every observing module, in registration order, as
     * the modules are when observing begins. An observer that throws changes nothing, and is
     * reported once per module and datafile revision.
     */
    void observe(Evaluation evaluation, java.util.Map<String, Object> context, String source) {
        FeaturevisorModule[] observing = membership.observers;
        if (observing.length == 0) return;
        ObserveEvaluationOptions options = new ObserveEvaluationOptions(source, context);
        for (FeaturevisorModule module : observing) {
            java.util.function.BiConsumer<Evaluation, ObserveEvaluationOptions> hook = module.getObserveEvaluation();
            if (hook == null) continue;
            try {
                hook.accept(evaluation, options);
            } catch (Throwable error) {
                // The JVM's own failures, such as running out of memory, are thrown on.
                Evaluate.throwIfJvmFailure(error);
                try {
                    observerFailed(module, evaluation, error);
                } catch (Throwable reporting) {
                    // Reporting it must not escape the getter or stop the observers after it.
                    Evaluate.throwIfJvmFailure(reporting);
                }
            }
        }
    }

    private void observerFailed(FeaturevisorModule module, Evaluation evaluation, Throwable error) {
        InstanceEvaluationDataProvider current = datafile != null ? datafile.get() : null;
        if (current != null && !current.firstObserverFailure(module)) return;
        java.util.Map<String, Object> details = new java.util.HashMap<>();
        details.put("type", evaluation != null ? evaluation.getType() : null);
        details.put("key", evaluation != null ? evaluation.getKey() : null);
        report(new FeaturevisorDiagnostic()
            .level(FeaturevisorLogLevel.ERROR)
            .code("module_observer_error")
            .message("observeEvaluation failed")
            .moduleName(module.getName())
            .details(details)
            .originalError(error), null);
    }

    public EvaluateOptions executeBeforeModules(EvaluateOptions options) {
        EvaluateOptions currentOptions = options;
        for (FeaturevisorModule module : phaseModules()) {
            if (module.getBeforeEvaluation() != null) {
                currentOptions = module.getBeforeEvaluation().apply(currentOptions);
                // An evaluation fails in any phase rather than going on with no options.
                if (currentOptions == null) {
                    throw new IllegalStateException("beforeEvaluation of "
                        + (module.getName() != null ? module.getName() : "a module") + " returned no options");
                }
            }
        }
        return currentOptions;
    }

    public Evaluation executeAfterModules(Evaluation evaluation, EvaluateOptions options) {
        Evaluation currentEvaluation = evaluation;
        String key = null;
        for (FeaturevisorModule module : phaseModules()) {
            if (module.getAfterEvaluation() != null) {
                if (key == null) key = evaluation.getKey();
                Evaluation next = module.getAfterEvaluation().apply(currentEvaluation, options);
                // An evaluation fails in any phase rather than reaching the caller as nothing.
                if (next == null) {
                    throw new IllegalStateException("afterEvaluation of "
                        + (module.getName() != null ? module.getName() : "a module") + " returned no evaluation");
                }
                // A new evaluation that names no entry keeps the key the phase began with, before
                // anything observes it. Nothing writes into an evaluation after this phase.
                if (next != currentEvaluation && next.getKey() == null) next.setKey(key);
                currentEvaluation = next;
            }
        }
        return currentEvaluation;
    }

    public String executeBucketKeyModules(ConfigureBucketKeyOptions options) {
        String currentBucketKey = options.getBucketKey();
        for (FeaturevisorModule module : membership.modules) {
            if (module.getBucketKey() != null) {
                currentBucketKey = module.getBucketKey().configure(new ConfigureBucketKeyOptions(
                    options.getFeatureKey(),
                    options.getContext(),
                    options.getBucketBy(),
                    currentBucketKey
                ));
            }
        }
        return currentBucketKey;
    }

    public int executeBucketValueModules(ConfigureBucketValueOptions options) {
        int currentBucketValue = options.getBucketValue();
        for (FeaturevisorModule module : membership.modules) {
            if (module.getBucketValue() != null) {
                currentBucketValue = module.getBucketValue().configure(new ConfigureBucketValueOptions(
                    options.getFeatureKey(),
                    options.getBucketKey(),
                    options.getContext(),
                    currentBucketValue
                ));
            }
        }
        return currentBucketValue;
    }

    public void closeAll() {
        Membership closing;
        synchronized (lock) {
            closing = membership;
            if (closing.modules.isEmpty()) return;
            membership = new Membership(List.of(), NONE, closing.revision + 1);
        }
        for (FeaturevisorModule module : closing.modules) {
            module.left(this);
            if (clearModuleDiagnosticSubscriptions != null) {
                clearModuleDiagnosticSubscriptions.accept(module);
            }
            closeModule(module);
        }
    }

    private void closeModule(FeaturevisorModule module) {
        if (module == null || module.getClose() == null) {
            return;
        }

        try {
            module.getClose().run();
        } catch (Throwable error) {
            report(new FeaturevisorDiagnostic()
                .level(FeaturevisorLogLevel.ERROR)
                .code("module_close_error")
                .message("Module close failed")
                .moduleName(module.getName())
                .originalError(error), null);
        }
    }

    private void report(FeaturevisorDiagnostic diagnostic, FeaturevisorModule module) {
        if (diagnosticReporter != null) {
            diagnosticReporter.report(diagnostic, module);
        }
    }
}

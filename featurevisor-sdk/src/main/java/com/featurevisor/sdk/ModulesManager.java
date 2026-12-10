package com.featurevisor.sdk;

import java.util.ArrayList;
import java.util.List;

final class ModulesManager {
    private static final FeaturevisorModule[] NONE = new FeaturevisorModule[0];

    private final List<FeaturevisorModule> modules = new java.util.concurrent.CopyOnWriteArrayList<>();
    /**
     * The modules that observe, in registration order, rebuilt whenever the modules or their
     * observers change, so an evaluation with no observer checks one length.
     */
    private volatile FeaturevisorModule[] observers = NONE;
    private volatile long revision;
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
        if (name != null && !name.isBlank() && modules.stream().anyMatch(existingModule -> name.equals(existingModule.getName()))) {
            report(new FeaturevisorDiagnostic()
                .level(FeaturevisorLogLevel.ERROR)
                .code("duplicate_module")
                .message("Duplicate module name")
                .moduleName(name), null);
            return null;
        }

        if (module.getSetup() != null && moduleApiFactory != null) {
            try {
                module.getSetup().accept(moduleApiFactory.create(module));
            } catch (Throwable error) {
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

        modules.add(module);
        module.joined(this);
        refreshObservers();
        revision++;
        return () -> remove(module);
    }

    public void remove(String name) {
        if (name == null) {
            return;
        }
        List<FeaturevisorModule> toRemove = new ArrayList<>();
        for (FeaturevisorModule module : modules) {
            if (name.equals(module.getName())) {
                toRemove.add(module);
            }
        }
        for (FeaturevisorModule module : toRemove) {
            remove(module);
        }
    }

    public void remove(FeaturevisorModule module) {
        if (module == null) {
            return;
        }
        if (modules.remove(module)) {
            module.left(this);
            refreshObservers();
            revision++;
            if (clearModuleDiagnosticSubscriptions != null) {
                clearModuleDiagnosticSubscriptions.accept(module);
            }
            closeModule(module);
        }
    }

    public List<FeaturevisorModule> getAll() {
        return new ArrayList<>(modules);
    }

    // CopyOnWriteArrayList captures membership when the phase obtains its iterator.
    Iterable<FeaturevisorModule> phaseModules() { return modules; }

    long getRevision() { return revision; }

    /**
     * Rebuilds the observers from the modules as they are now. Serialized, so the last rebuild
     * reads every change made before it.
     */
    synchronized void refreshObservers() {
        List<FeaturevisorModule> observing = new ArrayList<>();
        for (FeaturevisorModule module : modules) {
            if (module.getObserveEvaluation() != null) observing.add(module);
        }
        observers = observing.isEmpty() ? NONE : observing.toArray(NONE);
    }

    /** Whether any module observes, the one check an evaluation makes when none does. */
    boolean observes() { return observers.length != 0; }

    /**
     * Hands an evaluation the caller gets to every observing module, in registration order, as
     * the modules are when observing begins. An observer that throws changes nothing, and is
     * reported once per module and datafile revision.
     */
    void observe(Evaluation evaluation, java.util.Map<String, Object> context, String source) {
        FeaturevisorModule[] observing = observers;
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
                observerFailed(module, evaluation, error);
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
        for (FeaturevisorModule module : modules) {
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
        for (FeaturevisorModule module : modules) {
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
        if (!modules.isEmpty()) revision++;
        for (FeaturevisorModule module : new ArrayList<>(modules)) {
            module.left(this);
            if (clearModuleDiagnosticSubscriptions != null) {
                clearModuleDiagnosticSubscriptions.accept(module);
            }
            closeModule(module);
        }
        modules.clear();
        refreshObservers();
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

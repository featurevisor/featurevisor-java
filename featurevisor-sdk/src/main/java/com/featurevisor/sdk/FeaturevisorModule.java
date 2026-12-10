package com.featurevisor.sdk;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;

public class FeaturevisorModule {
    private final String id = UUID.randomUUID().toString();
    private String name;
    private Consumer<FeaturevisorModuleApi> setup;
    private Function<EvaluateOptions, EvaluateOptions> beforeEvaluation;
    private ConfigureBucketKey bucketKey;
    private ConfigureBucketValue bucketValue;
    private BiFunction<Evaluation, EvaluateOptions, Evaluation> afterEvaluation;
    private volatile BiConsumer<Evaluation, ObserveEvaluationOptions> observeEvaluation;
    private Runnable close;
    /**
     * The module lists of the instances this module is added to, told when it starts or stops
     * observing. Weak, since a module can outlive an instance nobody closed, kept in a static
     * field say, and must not keep it and its datafile alive. Guarded by {@link #lock}.
     */
    private List<WeakReference<ModulesManager>> managers;
    private final Object lock = new Object();

    public FeaturevisorModule(String name) {
        this.name = name;
    }

    public String getId() { return id; }
    public String getName() { return name; }
    public Consumer<FeaturevisorModuleApi> getSetup() { return setup; }
    public Function<EvaluateOptions, EvaluateOptions> getBeforeEvaluation() { return beforeEvaluation; }
    public ConfigureBucketKey getBucketKey() { return bucketKey; }
    public ConfigureBucketValue getBucketValue() { return bucketValue; }
    public BiFunction<Evaluation, EvaluateOptions, Evaluation> getAfterEvaluation() { return afterEvaluation; }
    public BiConsumer<Evaluation, ObserveEvaluationOptions> getObserveEvaluation() { return observeEvaluation; }
    public Runnable getClose() { return close; }

    public void setName(String name) { this.name = name; }
    public void setSetup(Consumer<FeaturevisorModuleApi> setup) { this.setup = setup; }
    /**
     * Runs before every evaluation, a package's included, in registration order, and returns the
     * options it continues with. To change them, return new options, such as
     * {@code options.copy().context(context)} with a new context map, rather than writing into
     * the options or the context given, which other evaluations of the same call share. A
     * module that returns {@code null} fails the evaluation, naming the module.
     */
    public void setBeforeEvaluation(Function<EvaluateOptions, EvaluateOptions> value) { this.beforeEvaluation = value; }
    public void setBucketKey(ConfigureBucketKey bucketKey) { this.bucketKey = bucketKey; }
    public void setBucketValue(ConfigureBucketValue bucketValue) { this.bucketValue = bucketValue; }
    /**
     * Runs after every evaluation that completes, a package's included, in registration order,
     * and returns the evaluation the caller gets. Check {@link Evaluation#getType()} before
     * changing one, and change it by returning a new evaluation, such as
     * {@code evaluation.copy()} with the change, rather than changing the one given: a package's
     * details may be shared between evaluations and read only. A module that returns
     * {@code null} fails the evaluation, naming the module.
     */
    public void setAfterEvaluation(BiFunction<Evaluation, EvaluateOptions, Evaluation> value) { this.afterEvaluation = value; }

    /**
     * Sees every evaluation the caller gets, errors included, once each, after
     * {@code afterEvaluation}. The evaluation is the caller's own, so read it and never change
     * it. An exception it throws is reported once per module and datafile revision as
     * {@code module_observer_error}, and the modules after it still observe. It can be set
     * after the module is added.
     */
    public void setObserveEvaluation(BiConsumer<Evaluation, ObserveEvaluationOptions> value) {
        List<ModulesManager> told = new ArrayList<>();
        synchronized (lock) {
            this.observeEvaluation = value;
            if (managers != null) {
                for (Iterator<WeakReference<ModulesManager>> each = managers.iterator(); each.hasNext();) {
                    ModulesManager manager = each.next().get();
                    if (manager == null) each.remove();
                    else told.add(manager);
                }
            }
        }
        for (ModulesManager manager : told) manager.refreshObservers();
    }
    public void setClose(Runnable close) { this.close = close; }

    public FeaturevisorModule setup(Consumer<FeaturevisorModuleApi> setup) {
        this.setup = setup;
        return this;
    }

    /** See {@link #setBeforeEvaluation}. */
    public FeaturevisorModule beforeEvaluation(Function<EvaluateOptions, EvaluateOptions> value) { this.beforeEvaluation = value; return this; }

    public FeaturevisorModule bucketKey(ConfigureBucketKey bucketKey) {
        this.bucketKey = bucketKey;
        return this;
    }

    public FeaturevisorModule bucketValue(ConfigureBucketValue bucketValue) {
        this.bucketValue = bucketValue;
        return this;
    }

    /** See {@link #setAfterEvaluation}. */
    public FeaturevisorModule afterEvaluation(BiFunction<Evaluation, EvaluateOptions, Evaluation> value) { this.afterEvaluation = value; return this; }

    /** See {@link #setObserveEvaluation}. */
    public FeaturevisorModule observeEvaluation(BiConsumer<Evaluation, ObserveEvaluationOptions> value) {
        setObserveEvaluation(value);
        return this;
    }

    public FeaturevisorModule close(Runnable close) {
        this.close = close;
        return this;
    }

    /** Joins an instance's module list, which then keeps its observers current with this module's. */
    void joined(ModulesManager manager) {
        synchronized (lock) {
            if (managers == null) managers = new ArrayList<>(1);
            managers.removeIf(each -> each.get() == null);
            managers.add(new WeakReference<>(manager));
        }
    }

    void left(ModulesManager manager) {
        synchronized (lock) {
            if (managers == null) return;
            for (Iterator<WeakReference<ModulesManager>> each = managers.iterator(); each.hasNext();) {
                ModulesManager joined = each.next().get();
                if (joined == null || joined == manager) {
                    each.remove();
                    if (joined == manager) return;
                }
            }
        }
    }
}

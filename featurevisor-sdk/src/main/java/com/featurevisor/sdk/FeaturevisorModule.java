package com.featurevisor.sdk;

import java.util.ArrayList;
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
    /** The instances' module lists this module is in, told when it starts or stops observing. Guarded by this. */
    private List<ModulesManager> managers;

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
    public void setBeforeEvaluation(Function<EvaluateOptions, EvaluateOptions> value) { this.beforeEvaluation = value; }
    public void setBucketKey(ConfigureBucketKey bucketKey) { this.bucketKey = bucketKey; }
    public void setBucketValue(ConfigureBucketValue bucketValue) { this.bucketValue = bucketValue; }
    public void setAfterEvaluation(BiFunction<Evaluation, EvaluateOptions, Evaluation> value) { this.afterEvaluation = value; }

    /**
     * Sees every evaluation the caller gets, errors included, once each, after
     * {@code afterEvaluation}. It cannot change the answer: read the evaluation, never change
     * it. An exception it throws is reported once per module and datafile revision as
     * {@code module_observer_error}, and the modules after it still observe. It can be set
     * after the module is added.
     */
    public void setObserveEvaluation(BiConsumer<Evaluation, ObserveEvaluationOptions> value) {
        List<ModulesManager> told;
        synchronized (this) {
            this.observeEvaluation = value;
            told = managers == null ? List.of() : new ArrayList<>(managers);
        }
        for (ModulesManager manager : told) manager.refreshObservers();
    }
    public void setClose(Runnable close) { this.close = close; }

    public FeaturevisorModule setup(Consumer<FeaturevisorModuleApi> setup) {
        this.setup = setup;
        return this;
    }

    public FeaturevisorModule beforeEvaluation(Function<EvaluateOptions, EvaluateOptions> value) { this.beforeEvaluation = value; return this; }

    public FeaturevisorModule bucketKey(ConfigureBucketKey bucketKey) {
        this.bucketKey = bucketKey;
        return this;
    }

    public FeaturevisorModule bucketValue(ConfigureBucketValue bucketValue) {
        this.bucketValue = bucketValue;
        return this;
    }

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
    synchronized void joined(ModulesManager manager) {
        if (managers == null) managers = new ArrayList<>(1);
        managers.add(manager);
    }

    synchronized void left(ModulesManager manager) {
        if (managers != null) managers.remove(manager);
    }
}

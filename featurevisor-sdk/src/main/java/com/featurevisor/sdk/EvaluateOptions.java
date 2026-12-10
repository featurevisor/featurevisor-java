package com.featurevisor.sdk;

import com.featurevisor.sdk.VariableSchema;
import java.util.Map;

/**
 * Options for evaluation in Featurevisor SDK
 * Contains all the parameters needed for evaluating a feature, variation, or variable
 */
public class EvaluateOptions {
    // Evaluation parameters
    private String type;
    private String featureKey;
    private String variableKey;
    /** A package entry's key, such as a schema's, when the evaluation is a package's own. */
    private String key;
    private boolean globalVariable;

    // Dependencies
    private Map<String, Object> context;
    private DiagnosticReporter diagnostics;
    private ModulesManager modulesManager;
    private InstanceEvaluationDataProvider evaluationData;
    private java.util.function.Supplier<InstanceEvaluationDataProvider> dataSource;

    // Override options
    private Map<String, Object> stickyFeatures;
    private Map<String, Object> stickyVariables;
    private String defaultVariationValue;
    private Object defaultVariableValue;
    private boolean defaultVariableValueSet;
    private EvaluationSession session;
    private DependencyOf dependencyOf;
    private String dependencyPurpose;
    /** Readers for leaves only a package can answer, such as {@code input}. */
    private Map<String, ConditionReader> readers;
    /**
     * Set on the reads a bulk getter makes for its result, which observers see as {@code bulk}.
     * It goes down the call, so another thread's read, or one a module makes meanwhile, is not.
     */
    private boolean bulk;
    interface StickySource { StickyState read(); }
    static final class StickyState {
        final Map<String, Object> features;
        final Map<String, Object> variables;
        final String generation;
        StickyState(Map<String, Object> features, Map<String, Object> variables, String generation) {
            this.features = features;
            this.variables = variables;
            this.generation = generation;
        }
    }
    private StickySource stickySource;
    private boolean inheritedStickyFeatures;
    private boolean inheritedStickyVariables;

    // Constructors
    public EvaluateOptions() {}

    public EvaluateOptions(String type, String featureKey) {
        this.type = type;
        this.featureKey = featureKey;
    }

    public EvaluateOptions(String type, String featureKey, String variableKey) {
        this.type = type;
        this.featureKey = featureKey;
        this.variableKey = variableKey;
    }

    // Getters
    public String getType() { return type; }
    public String getFeatureKey() { return featureKey; }
    public String getVariableKey() { return variableKey; }
    /** A package entry's key, such as {@code signUp} when {@link #getType()} is {@code schema}. */
    public String getKey() { return key; }
    public boolean isGlobalVariable() { return globalVariable; }
    public Map<String, Object> getContext() { return context; }
    DiagnosticReporter getDiagnostics() { return diagnostics; }
    ModulesManager getModulesManager() { return modulesManager; }
    InstanceEvaluationDataProvider getInstanceEvaluationDataProvider() { return evaluationData; }
    public Map<String, Object> getStickyFeatures() { return stickyFeatures; }
    public Map<String, Object> getStickyVariables() { return stickyVariables; }
    public String getDefaultVariationValue() { return defaultVariationValue; }
    public Object getDefaultVariableValue() { return defaultVariableValue; }
    public boolean hasDefaultVariableValue() { return defaultVariableValueSet; }
    EvaluationSession getSession() {
        if (session == null) session = new EvaluationSession();
        return session;
    }
    public DependencyOf getDependencyOf() { return dependencyOf; }
    public String getDependencyPurpose() { return dependencyPurpose; }
    public void setDependencyPurpose(String value) { dependencyPurpose = value; }
    StickySource getStickySource() { return stickySource; }
    String getSourceGeneration() { return stickySource == null ? null : stickySource.read().generation; }
    boolean inheritsStickyFeatures() { return inheritedStickyFeatures; }
    boolean inheritsStickyVariables() { return inheritedStickyVariables; }

    // Setters
    public void setType(String type) { this.type = type; }
    public void setFeatureKey(String featureKey) { this.featureKey = featureKey; }
    public void setVariableKey(String variableKey) { this.variableKey = variableKey; }
    public void setGlobalVariable(boolean value) { this.globalVariable = value; }
    public void setContext(Map<String, Object> context) { this.context = context; }
    void setDiagnostics(DiagnosticReporter diagnostics) { this.diagnostics = diagnostics; }
    void setModulesManager(ModulesManager modulesManager) { this.modulesManager = modulesManager; }
    void setInstanceEvaluationDataProvider(InstanceEvaluationDataProvider evaluationData) { this.evaluationData = evaluationData; }
    void setDataSource(java.util.function.Supplier<InstanceEvaluationDataProvider> source) { dataSource = source; }
    void refreshDatafile() { if (dataSource != null) evaluationData = dataSource.get(); }
    InstanceEvaluationDataProvider getCurrentDatafile() { return dataSource == null ? evaluationData : dataSource.get(); }
    public void setStickyFeatures(Map<String, Object> value) { this.stickyFeatures = value; }
    public void setStickyVariables(Map<String, Object> value) { this.stickyVariables = value; }
    public void setDefaultVariationValue(String defaultVariationValue) { this.defaultVariationValue = defaultVariationValue; }
    public void setDefaultVariableValue(Object defaultVariableValue) {
        this.defaultVariableValue = defaultVariableValue;
        this.defaultVariableValueSet = true;
    }
    void setSession(EvaluationSession session) { this.session = session; }
    Map<String, ConditionReader> getReaders() { return readers; }
    boolean isBulk() { return bulk; }
    EvaluateOptions bulk(boolean value) { this.bulk = value; return this; }
    EvaluateOptions key(String value) { this.key = value; return this; }
    EvaluateOptions readers(Map<String, ConditionReader> value) { this.readers = value; return this; }
    public void setDependencyOf(DependencyOf dependencyOf) { this.dependencyOf = dependencyOf; }
    void setStickySource(StickySource source, boolean features, boolean variables) {
        stickySource = source;
        inheritedStickyFeatures = features;
        inheritedStickyVariables = variables;
    }
    void setInheritedStickyFeatures(boolean value) { inheritedStickyFeatures = value; }
    void setInheritedStickyVariables(boolean value) { inheritedStickyVariables = value; }
    void clearRequestSource() { stickySource = null; dataSource = null; }
    void refreshSticky() {
        if (stickySource == null) return;
        StickyState state = stickySource.read();
        if (inheritedStickyFeatures) stickyFeatures = state.features;
        if (inheritedStickyVariables) stickyVariables = state.variables;
    }

    // Builder pattern methods
    public EvaluateOptions type(String type) {
        this.type = type;
        return this;
    }

    public EvaluateOptions featureKey(String featureKey) {
        this.featureKey = featureKey;
        return this;
    }

    public EvaluateOptions variableKey(String variableKey) {
        this.variableKey = variableKey;
        return this;
    }

    public EvaluateOptions context(Map<String, Object> context) {
        this.context = context;
        return this;
    }

    EvaluateOptions diagnostics(DiagnosticReporter diagnostics) {
        this.diagnostics = diagnostics;
        return this;
    }

    EvaluateOptions modulesManager(ModulesManager modulesManager) {
        this.modulesManager = modulesManager;
        return this;
    }

    EvaluateOptions evaluationData(InstanceEvaluationDataProvider evaluationData) {
        this.evaluationData = evaluationData;
        return this;
    }

    public EvaluateOptions stickyFeatures(Map<String, Object> value) { this.stickyFeatures = value; return this; }
    public EvaluateOptions stickyVariables(Map<String, Object> value) { this.stickyVariables = value; return this; }
    public EvaluateOptions globalVariable(boolean value) { this.globalVariable = value; return this; }
    public EvaluateOptions dependencyOf(DependencyOf value) { this.dependencyOf = value; return this; }

    public EvaluateOptions defaultVariationValue(String defaultVariationValue) {
        this.defaultVariationValue = defaultVariationValue;
        return this;
    }

    public EvaluateOptions defaultVariableValue(Object defaultVariableValue) {
        this.defaultVariableValue = defaultVariableValue;
        this.defaultVariableValueSet = true;
        return this;
    }

    EvaluateOptions defaultVariableValue(Object defaultVariableValue, boolean isSet) {
        this.defaultVariableValue = defaultVariableValue;
        this.defaultVariableValueSet = isSet;
        return this;
    }

    /**
     * Create a copy of this EvaluateOptions with new values
     * @return A new EvaluateOptions instance with the same values
     */
    public EvaluateOptions copy() {
        EvaluateOptions copy = new EvaluateOptions();
        copy.type = this.type;
        copy.featureKey = this.featureKey;
        copy.variableKey = this.variableKey;
        copy.key = this.key;
        copy.context = this.context;
        copy.diagnostics = this.diagnostics;
        copy.modulesManager = this.modulesManager;
        copy.evaluationData = this.evaluationData;
        copy.dataSource = this.dataSource;
        copy.stickyFeatures = this.stickyFeatures;
        copy.stickyVariables = this.stickyVariables;
        copy.globalVariable = this.globalVariable;
        copy.defaultVariationValue = this.defaultVariationValue;
        copy.defaultVariableValue = this.defaultVariableValue;
        copy.defaultVariableValueSet = this.defaultVariableValueSet;
        copy.session = this.session;
        copy.dependencyOf = this.dependencyOf;
        copy.dependencyPurpose = this.dependencyPurpose;
        copy.readers = this.readers;
        copy.bulk = this.bulk;
        copy.stickySource = this.stickySource;
        copy.inheritedStickyFeatures = this.inheritedStickyFeatures;
        copy.inheritedStickyVariables = this.inheritedStickyVariables;
        return copy;
    }

    /**
     * Create a copy of this EvaluateOptions with a new type
     * @param type The new type
     * @return A new EvaluateOptions instance with the new type
     */
    public EvaluateOptions withType(String type) {
        EvaluateOptions copy = copy();
        copy.type = type;
        return copy;
    }

    @Override
    public String toString() {
        return "EvaluateOptions{" +
                "type='" + type + '\'' +
                ", featureKey='" + featureKey + '\'' +
                ", variableKey='" + variableKey + '\'' +
                ", context=" + context +
                ", diagnostics=" + diagnostics +
                ", modulesManager=" + modulesManager +
                ", evaluationData=" + evaluationData +
                ", stickyFeatures=" + stickyFeatures +
                ", stickyVariables=" + stickyVariables +
                ", defaultVariationValue=" + defaultVariationValue +
                ", defaultVariableValue=" + defaultVariableValue +
                '}';
    }
}

package com.featurevisor.sdk;

import com.featurevisor.sdk.Bucket;
import com.featurevisor.sdk.Feature;
import com.featurevisor.sdk.Variation;
import com.featurevisor.sdk.VariableSchema;
import java.util.Map;
import java.util.List;

/**
 * Evaluation result for Featurevisor SDK
 * Represents the result of evaluating a feature, variation, or variable, or a package's
 * evaluation of one of its entries, such as a schema validation, whose type is the
 * package's own, such as {@code schema}, with its answer in {@link #getDetails()}.
 */
public class Evaluation {
    // Evaluation types
    public static final String TYPE_FLAG = "flag";
    public static final String TYPE_VARIATION = "variation";
    public static final String TYPE_VARIABLE = "variable";

    // Evaluation reasons
    public static final String REASON_FEATURE_NOT_FOUND = "feature_not_found";
    public static final String REASON_DISABLED = "disabled";
    public static final String REASON_CONDITIONS_UNMET = "conditions_unmet";
    public static final String REASON_VARIABLE_COMPOSED = "variable_composed";
    public static final String REASON_NO_VARIATIONS = "no_variations";
    public static final String REASON_VARIATION_DISABLED = "variation_disabled";
    public static final String REASON_VARIABLE_NOT_FOUND = "variable_not_found";
    public static final String REASON_VARIABLE_DEFAULT = "variable_default";
    public static final String REASON_VARIABLE_DISABLED = "variable_disabled";
    public static final String REASON_VARIABLE_OVERRIDE_RULE = "variable_override_rule";
    public static final String REASON_VARIABLE_OVERRIDE_VARIATION = "variable_override_variation";
    public static final String REASON_NO_MATCH = "no_match";
    public static final String REASON_FORCED = "forced";
    public static final String REASON_STICKY = "sticky";
    public static final String REASON_RULE = "rule";
    public static final String REASON_ALLOCATED = "allocated";
    public static final String REASON_ERROR = "error";

    // Required fields
    private String type;
    /** Set for a package's evaluation. A feature's or a global variable's reads its key from the others. */
    private String key;
    private String featureKey;
    private String reason;
    /** A package's answer, such as a schema validation's. */
    private Object details;

    // Common fields
    private String bucketKey;
    private Integer bucketValue;
    private String ruleKey;
    private Exception error;
    private Boolean enabled;
    private Map<String, Object> traffic;
    private Integer forceIndex;
    private Map<String, Object> force;
    private Object conditions;
    private Map<String, Object> stickyFeature;

    // Variation fields
    private Variation variation;
    private String variationValue;

    // Variable fields
    private String variableKey;
    private Object variableValue;
    private boolean variableValueSet;
    private VariableSchema variableSchema;
    private GlobalVariable variable;
    private Integer variableOverrideIndex;
    private String variableOverrideKey;
    private List<String> variableOverridePath;
    private List<List<String>> variableOverridePaths;

    // Required feature fields
    private String requiredFeatureKey;
    private String requiredVariation;
    private String actualVariation;

    // Constructors
    public Evaluation() {}

    public Evaluation(String type, String featureKey, String reason) {
        this.type = type;
        this.featureKey = featureKey;
        this.reason = reason;
    }

    // Getters
    public String getType() { return type; }

    /**
     * The datafile entry the evaluation read: the feature's key for flags, variations and a
     * feature's variables, the one a module's {@code beforeEvaluation} redirected to included,
     * a global variable's own key, and a package entry's key, such as a schema's.
     */
    public String getKey() {
        if (key != null) return key;
        return featureKey != null ? featureKey : variableKey;
    }

    public String getFeatureKey() { return featureKey; }
    public String getReason() { return reason; }

    /** A package's answer, such as a schema validation's, or null for a feature's or a variable's evaluation. */
    public Object getDetails() { return details; }
    public String getBucketKey() { return bucketKey; }
    public Integer getBucketValue() { return bucketValue; }
    public String getRuleKey() { return ruleKey; }
    /** The failure when the reason is {@code error}, written as JSON by its message. */
    @com.fasterxml.jackson.databind.annotation.JsonSerialize(using = EvaluationJson.ErrorWriter.class)
    public Exception getError() { return error; }
    public Boolean getEnabled() { return enabled; }
    public Map<String, Object> getTraffic() { return traffic; }
    public Integer getForceIndex() { return forceIndex; }
    public Map<String, Object> getForce() { return force; }
    public Object getConditions() { return conditions; }
    public Map<String, Object> getStickyFeature() { return stickyFeature; }
    public Variation getVariation() { return variation; }
    public String getVariationValue() { return variationValue; }
    public String getVariableKey() { return variableKey; }
    public Object getVariableValue() { return variableValue; }
    public boolean hasVariableValue() { return variableValueSet; }
    public VariableSchema getVariableSchema() { return variableSchema; }
    public GlobalVariable getVariable() { return variable; }
    public Integer getVariableOverrideIndex() { return variableOverrideIndex; }
    public String getVariableOverrideKey() { return variableOverrideKey; }
    public List<String> getVariableOverridePath() { return variableOverridePath; }
    public List<List<String>> getVariableOverridePaths() { return variableOverridePaths; }
    public String getRequiredFeatureKey() { return requiredFeatureKey; }
    public String getRequiredVariation() { return requiredVariation; }
    public String getActualVariation() { return actualVariation; }

    // Setters
    public void setType(String type) { this.type = type; }
    public void setKey(String key) { this.key = key; }
    public void setDetails(Object details) { this.details = details; }
    public void setFeatureKey(String featureKey) { this.featureKey = featureKey; }
    public void setReason(String reason) { this.reason = reason; }
    public void setBucketKey(String bucketKey) { this.bucketKey = bucketKey; }
    public void setBucketValue(Integer bucketValue) { this.bucketValue = bucketValue; }
    public void setRuleKey(String ruleKey) { this.ruleKey = ruleKey; }
    @com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = EvaluationJson.ErrorReader.class)
    public void setError(Exception error) { this.error = error; }
    public void setEnabled(Boolean enabled) { this.enabled = enabled; }
    public void setTraffic(Map<String, Object> traffic) { this.traffic = traffic; }
    public void setForceIndex(Integer forceIndex) { this.forceIndex = forceIndex; }
    public void setForce(Map<String, Object> force) { this.force = force; }
    public void setStickyFeature(Map<String, Object> value) { this.stickyFeature = value; }
    public void setVariation(Variation variation) { this.variation = variation; }
    public void setVariationValue(String variationValue) { this.variationValue = variationValue; }
    public void setVariableKey(String variableKey) { this.variableKey = variableKey; }
    public void setVariableValue(Object variableValue) { this.variableValue = variableValue; this.variableValueSet = true; }
    public void setVariableSchema(VariableSchema variableSchema) { this.variableSchema = variableSchema; }
    public void setVariable(GlobalVariable variable) { this.variable = variable; }
    public void setVariableOverrideIndex(Integer variableOverrideIndex) { this.variableOverrideIndex = variableOverrideIndex; }
    public void setVariableOverrideKey(String value) { this.variableOverrideKey = value; }
    public void setVariableOverridePath(List<String> value) { this.variableOverridePath = value; }
    public void setVariableOverridePaths(List<List<String>> value) { this.variableOverridePaths = value; }
    public void setRequiredFeatureKey(String requiredFeatureKey) { this.requiredFeatureKey = requiredFeatureKey; }
    public void setRequiredVariation(String requiredVariation) { this.requiredVariation = requiredVariation; }
    public void setActualVariation(String actualVariation) { this.actualVariation = actualVariation; }

    // Builder pattern methods
    public Evaluation type(String type) {
        this.type = type;
        return this;
    }

    public Evaluation key(String key) {
        this.key = key;
        return this;
    }

    public Evaluation details(Object details) {
        this.details = details;
        return this;
    }

    public Evaluation featureKey(String featureKey) {
        this.featureKey = featureKey;
        return this;
    }

    public Evaluation reason(String reason) {
        this.reason = reason;
        return this;
    }

    public Evaluation bucketKey(String bucketKey) {
        this.bucketKey = bucketKey;
        return this;
    }

    public Evaluation bucketValue(Integer bucketValue) {
        this.bucketValue = bucketValue;
        return this;
    }

    public Evaluation ruleKey(String ruleKey) {
        this.ruleKey = ruleKey;
        return this;
    }

    public Evaluation error(Exception error) {
        this.error = error;
        return this;
    }

    public Evaluation enabled(Boolean enabled) {
        this.enabled = enabled;
        return this;
    }

    public Evaluation traffic(Map<String, Object> traffic) {
        this.traffic = traffic;
        return this;
    }

    public Evaluation forceIndex(Integer forceIndex) {
        this.forceIndex = forceIndex;
        return this;
    }

    public Evaluation force(Map<String, Object> force) {
        this.force = force;
        return this;
    }

    public Evaluation variation(Variation value) { variation = value; return this; }
    public Evaluation stickyFeature(Map<String, Object> value) { stickyFeature = value; return this; }
    public Evaluation conditions(Object value) { this.conditions = value; return this; }

    public Evaluation variationValue(String variationValue) {
        this.variationValue = variationValue;
        return this;
    }

    public Evaluation variableKey(String variableKey) {
        this.variableKey = variableKey;
        return this;
    }

    public Evaluation variableValue(Object variableValue) {
        this.variableValue = variableValue;
        this.variableValueSet = true;
        return this;
    }

    public Evaluation variableSchema(VariableSchema variableSchema) {
        this.variableSchema = variableSchema;
        return this;
    }
    public Evaluation variable(GlobalVariable value) { this.variable = value; return this; }

    public Evaluation variableOverrideIndex(Integer variableOverrideIndex) {
        this.variableOverrideIndex = variableOverrideIndex;
        return this;
    }
    public Evaluation variableOverrideKey(String value) { this.variableOverrideKey = value; return this; }
    public Evaluation variableOverridePath(List<String> value) { this.variableOverridePath = value; return this; }
    public Evaluation variableOverridePaths(List<List<String>> value) { this.variableOverridePaths = value; return this; }

    public Evaluation requiredFeatureKey(String requiredFeatureKey) {
        this.requiredFeatureKey = requiredFeatureKey;
        return this;
    }

    public Evaluation requiredVariation(String requiredVariation) {
        this.requiredVariation = requiredVariation;
        return this;
    }

    public Evaluation actualVariation(String actualVariation) {
        this.actualVariation = actualVariation;
        return this;
    }

    /**
     * Create a copy of this Evaluation
     * @return A new Evaluation instance with the same values
     */
    public Evaluation copy() {
        Evaluation copy = new Evaluation(this.type, this.featureKey, this.reason);
        copy.key = this.key;
        copy.details = this.details;
        copy.bucketKey = this.bucketKey;
        copy.bucketValue = this.bucketValue;
        copy.ruleKey = this.ruleKey;
        copy.error = this.error;
        copy.enabled = this.enabled;
        copy.traffic = this.traffic;
        copy.forceIndex = this.forceIndex;
        copy.force = this.force;
        copy.conditions = this.conditions;
        copy.stickyFeature = this.stickyFeature;
        copy.variation = this.variation;
        copy.variationValue = this.variationValue;
        copy.variableKey = this.variableKey;
        copy.variableValue = this.variableValue;
        copy.variableValueSet = this.variableValueSet;
        copy.variableSchema = this.variableSchema;
        copy.variable = this.variable;
        copy.variableOverrideIndex = this.variableOverrideIndex;
        copy.variableOverrideKey = this.variableOverrideKey;
        copy.variableOverridePath = this.variableOverridePath;
        copy.variableOverridePaths = this.variableOverridePaths;
        copy.requiredFeatureKey = this.requiredFeatureKey;
        copy.requiredVariation = this.requiredVariation;
        copy.actualVariation = this.actualVariation;
        return copy;
    }

    @Override
    public String toString() {
        return "Evaluation{" +
                "type='" + type + '\'' +
                ", key='" + getKey() + '\'' +
                ", featureKey='" + featureKey + '\'' +
                ", reason='" + reason + '\'' +
                ", bucketKey='" + bucketKey + '\'' +
                ", bucketValue=" + bucketValue +
                ", ruleKey='" + ruleKey + '\'' +
                ", error=" + error +
                ", enabled=" + enabled +
                ", traffic=" + traffic +
                ", forceIndex=" + forceIndex +
                ", force=" + force +
                ", stickyFeature=" + stickyFeature +
                ", variation=" + variation +
                ", variationValue=" + variationValue +
                ", variableKey='" + variableKey + '\'' +
                ", variableValue=" + variableValue +
                ", variableSchema=" + variableSchema +
                (details != null ? ", details=" + details : "") +
                '}';
    }
}

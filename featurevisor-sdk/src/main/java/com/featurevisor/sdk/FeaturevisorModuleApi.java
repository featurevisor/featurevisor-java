package com.featurevisor.sdk;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

public interface FeaturevisorModuleApi {
    String getRevision();

    Runnable onDiagnostic(FeaturevisorDiagnosticHandler handler);

    Runnable onDiagnostic(FeaturevisorDiagnosticHandler handler, FeaturevisorModuleDiagnosticOptions options);

    void reportDiagnostic(FeaturevisorDiagnostic diagnostic);

    /**
     * An entry of a datafile section, such as {@code getEntry("schemas", "signUp")},
     * as stored and never copied, so treat it as read only. Null when the section
     * or the entry is missing. A section is any top level datafile key besides the
     * SDK's own whose value is an object.
     */
    default Object getEntry(String section, String key) {
        throw new UnsupportedOperationException("This module API cannot read datafile sections");
    }

    /** The keys of a datafile section's entries, or an empty list for a missing section. */
    default List<String> getEntryKeys(String section) {
        throw new UnsupportedOperationException("This module API cannot read datafile sections");
    }

    /**
     * Answers conditions as Core writes them in datafiles, for a package's own
     * entries, with the instance's engine: segments, attributes, and feature and
     * variable leaves, which read through the getters in one dependency session,
     * with sticky values and modules. Readers answer leaves only the package
     * knows, such as {@code input}, and {@code valueFrom} naming a reader compares
     * two reads. {@code value} is always a value, never read. The context is merged
     * over the instance's, as a getter's is. Conditions can be JSON text. A
     * condition that cannot be answered, such as a dependency cycle, reports
     * {@code evaluation_error} and does not match.
     */
    default boolean matchConditions(Object conditions, Map<String, Object> context, MatchConditionsOptions options) {
        throw new UnsupportedOperationException("This module API cannot match conditions");
    }

    default boolean matchConditions(Object conditions, Map<String, Object> context) {
        return matchConditions(conditions, context, null);
    }

    /**
     * Evaluates a package's own entry as a getter evaluates a feature: the
     * request's context is merged over the instance's, and every module's
     * {@code beforeEvaluation} runs in registration order with options whose
     * {@link EvaluateOptions#getType()} is the request's type and whose
     * {@link EvaluateOptions#getKey()} is its key. The callback reads with the
     * context that results, and every condition it matches answers in this one
     * dependency session, with the entry as the requester of feature and variable
     * leaves. A module that throws reports {@code evaluation_error}, and the
     * evaluation goes on with the options before the modules. The callback's
     * result is returned as it is.
     */
    default <T> T evaluate(PackageEvaluationRequest request, Function<PackageEvaluationScope, T> callback) {
        throw new UnsupportedOperationException("This module API cannot evaluate a package entry");
    }
}

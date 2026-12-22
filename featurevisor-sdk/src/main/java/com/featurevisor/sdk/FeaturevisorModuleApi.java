package com.featurevisor.sdk;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

public interface FeaturevisorModuleApi {
    String getRevision();

    /**
     * A number that grows whenever what evaluations read can have changed: the datafile, the context,
     * sticky values or the modules. It grows before any listener hears of the change, so what a package
     * keeps under it is never older than what a listener sees, whichever of the two came first.
     */
    default long getGeneration() {
        throw new UnsupportedOperationException("This module API does not count changes");
    }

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
     * The first construct in conditions this SDK does not know, such as an operator from a newer release, in
     * words, or null when it knows them all, with the leaves the readers name known too. Conditions given as
     * text are parsed. {@link #matchConditions} answers such conditions as not matching, so a package whose
     * conditions tighten what it accepts asks this first, to fail closed instead. It reports nothing. A module
     * API from before it answers null.
     */
    default String findUnsupportedCondition(Object conditions, Map<String, ConditionReader> readers) {
        return null;
    }

    /**
     * Answers for a package's own entry, such as a schema validation, as a getter evaluates a
     * flag, through every phase. The request's context is merged over the instance's, and every
     * module's {@code beforeEvaluation} runs in registration order with options whose
     * {@link EvaluateOptions#getType()} is the request's type and whose
     * {@link EvaluateOptions#getKey()} is its key. The callback reads with the context that
     * results, every condition it matches answers in this one dependency session, with the
     * entry as the requester of feature and variable leaves, and it answers a
     * {@link PackageAnswer}. The evaluation built from it, with the request's type and key, goes
     * through {@code afterEvaluation} and is observed, so build the package's result from the
     * evaluation that comes back.
     *
     * <p>A failure answers {@code error}, with the error and one {@code evaluation_error}, and
     * {@code afterEvaluation} never sees it: an exception of a module in any phase, of the
     * callback, or of a condition that cannot be answered, such as a dependency cycle. Once a
     * condition has failed, every later {@code matchConditions} throws the same failure and the
     * answer is {@code error} whatever the callback returns, so a callback that catches cannot
     * answer in part. To fail, throw: a callback that answers {@code error}, or no reason, fails
     * as if it had thrown.
     */
    default Evaluation evaluate(PackageEvaluationRequest request, Function<PackageEvaluationScope, PackageAnswer> callback) {
        throw new UnsupportedOperationException("This module API cannot evaluate a package entry");
    }

    /**
     * Reads a package's own entry without answering for it, such as a field's description: the
     * context and {@code beforeEvaluation} as {@link #evaluate} has them, and the callback's
     * result returned as it is. {@code afterEvaluation} does not run and nothing is observed. A
     * module that throws in {@code beforeEvaluation} reports {@code evaluation_error}, and the
     * read goes on with the options before the modules. A condition that cannot be answered
     * reports {@code evaluation_error} and fails only itself. It was named {@code evaluate}
     * before the evaluation contract.
     */
    default <T> T read(PackageEvaluationRequest request, Function<PackageEvaluationScope, T> callback) {
        throw new UnsupportedOperationException("This module API cannot read a package entry");
    }
}

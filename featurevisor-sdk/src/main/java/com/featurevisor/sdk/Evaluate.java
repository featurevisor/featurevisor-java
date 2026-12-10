package com.featurevisor.sdk;

import com.featurevisor.sdk.Feature;
import com.featurevisor.sdk.VariableSchema;
import com.featurevisor.sdk.Force;
import java.util.Map;
import java.util.HashMap;
import java.util.List;
import java.util.ArrayList;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;

/**
 * Main evaluation logic for Featurevisor SDK
 * Handles the evaluation of features, variations, and variables
 */
final class Evaluate {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    /**
     * Runs every module's {@code beforeEvaluation} in registration order, as a
     * getter and a package evaluation do, keeping the session, the requester and
     * the sticky source each module's options would otherwise lose.
     */
    static EvaluateOptions beforeModules(EvaluateOptions opts) {
        EvaluationSession session = opts.getSession();
        ModulesManager modulesManager = opts.getModulesManager();
        EvaluateOptions options = opts;
        if (modulesManager != null) {
            for (FeaturevisorModule module : modulesManager.phaseModules()) {
                if (module.getBeforeEvaluation() != null) {
                    Map<String, Object> previousFeatures = options.getStickyFeatures();
                    Map<String, Object> previousVariables = options.getStickyVariables();
                    EvaluateOptions.StickySource source = options.getStickySource();
                    boolean inheritedFeatures = options.inheritsStickyFeatures();
                    boolean inheritedVariables = options.inheritsStickyVariables();
                    EvaluateOptions next = module.getBeforeEvaluation().apply(options);
                    // An evaluation fails in any phase rather than going on with no options.
                    if (next == null) {
                        throw new IllegalStateException("beforeEvaluation of "
                            + (module.getName() != null ? module.getName() : "a module") + " returned no options");
                    }
                    options = next;
                    session.retainCallbackOptions(options);
                    options.setSession(session);
                    options.setDependencyOf(opts.getDependencyOf());
                    options.setDependencyPurpose(opts.getDependencyPurpose());
                    if (options.getStickySource() == null) options.setStickySource(source, inheritedFeatures, inheritedVariables);
                    if (options.getStickyFeatures() != previousFeatures) options.setInheritedStickyFeatures(false);
                    if (options.getStickyVariables() != previousVariables) options.setInheritedStickyVariables(false);
                }
            }
        }
        options.refreshSticky();
        return options;
    }

    /**
     * Evaluates through every phase: {@code beforeEvaluation}, the evaluation,
     * {@code afterEvaluation} for one that completes, and, once the evaluation's session has
     * ended, {@code observeEvaluation} on what the caller gets, errors included.
     * @param opts The evaluation options
     * @return The evaluation result
     */
    public static Evaluation evaluateWithModules(EvaluateOptions opts) {
        EvaluationSession session = opts.getSession();
        boolean ownsRoot = session.beginRoot(DependencyOf.from(opts));
        session.retainCallbackOptions(opts);
        ModulesManager modulesManager = opts.getModulesManager();
        EvaluateOptions options = opts;
        Evaluation evaluation;
        boolean dependencyFailure = false;
        try {
            options = beforeModules(opts);
            session.updateCurrent(DependencyOf.from(options));

            // evaluate
            boolean completed = true;
            try {
                evaluation = evaluate(options);
                session.throwIfFatal();
            } catch (Throwable thrown) {
                // A failure while evaluating, such as a module's bucketKey hook that threw, is
                // reported as any failure is and never reaches afterEvaluation, while the call's
                // defaults still apply to it. A dependency failure fails the whole call instead.
                Exception e = failureOf(thrown);
                if (isDependencyFailure(e)) throw e;
                evaluation = failed(opts, options, e, true);
                completed = false;
            }
            if (completed && options.isGlobalVariable() && evaluation.getVariable() != null
                    && Boolean.TRUE.equals(evaluation.getVariable().getDeprecated())
                    && !Evaluation.REASON_STICKY.equals(evaluation.getReason())) {
                Map<String, Object> details = new HashMap<>();
                details.put("code", "deprecated_variable");
                details.put("variableKey", options.getVariableKey());
                details.put("evaluation", evaluation);
                options.getDiagnostics().warn("Variable is deprecated", details);
            }

            // The call's defaults apply to every evaluation, a failed one included.
            withDefault(evaluation, options);

            // run after modules, only for an evaluation that completes
            if (completed && modulesManager != null) {
                evaluation = modulesManager.executeAfterModules(evaluation, options);
            }
            session.throwIfFatal();
        } catch (Throwable thrown) {
            // Whatever a module throws fails the evaluation, and a small thread stack fails it
            // like the logical depth bound, instead of escaping a public getter.
            Exception e = failureOf(thrown);
            if (e instanceof EvaluationSession.RequirementFailure) {
                session.recordRequirementFailure((EvaluationSession.RequirementFailure) e);
            }
            // A dependency failure fails the complete public call. Nested getters rethrow
            // it, so only the call that started the session reports it.
            dependencyFailure = isDependencyFailure(e);
            // The call's defaults apply whatever failed.
            evaluation = withDefault(failed(opts, options, e, ownsRoot || !dependencyFailure), options);
        } finally {
            if (ownsRoot) session.endRoot();
        }
        // A dependency that failed is not observed: its failure reaches the evaluation that
        // asked for it, which is. How the evaluation was reached is read from the options the
        // call began with, which a module's beforeEvaluation cannot drop.
        if (modulesManager != null && modulesManager.observes()
                && !(dependencyFailure && opts.getDependencyOf() != null)) {
            modulesManager.observe(evaluation, options.getContext(), sourceOf(opts));
        }
        return evaluation;
    }

    /**
     * Gives a variation or a variable the call's default when it has no value of its own: one
     * that failed, wherever it failed, or one with nothing to serve.
     */
    private static Evaluation withDefault(Evaluation evaluation, EvaluateOptions options) {
        if (Evaluation.TYPE_VARIATION.equals(evaluation.getType())) {
            if (options.getDefaultVariationValue() != null
                    && evaluation.getVariationValue() == null && evaluation.getVariation() == null) {
                evaluation.variationValue(options.getDefaultVariationValue());
            }
        } else if (Evaluation.TYPE_VARIABLE.equals(evaluation.getType())
                && options.hasDefaultVariableValue() && !evaluation.hasVariableValue()) {
            evaluation.variableValue(options.getDefaultVariableValue());
        }
        return evaluation;
    }

    /** A cycle, a chain too deep, or a dependency that could not be evaluated, which fail the whole call. */
    private static boolean isDependencyFailure(Exception e) {
        return e instanceof EvaluationSession.Cycle || e instanceof EvaluationSession.RequirementFailure;
    }

    /**
     * A failed evaluation, named as a successful one would be, by the options after every
     * beforeEvaluation that ran, so a feature a module redirected to is the one named, in the
     * evaluation and in its diagnostic. A global variable has no feature key.
     */
    private static Evaluation failed(EvaluateOptions opts, EvaluateOptions options, Exception e, boolean report) {
        String type = options.getType();
        String featureKey = options.isGlobalVariable() ? null : options.getFeatureKey();
        String variableKey = options.getVariableKey();
        Evaluation evaluation = new Evaluation(type, featureKey, null)
            .reason(Evaluation.REASON_ERROR)
            .variableKey(variableKey)
            .error(e);
        if (report) {
            Map<String, Object> details = new HashMap<>();
            details.put("code", "evaluation_error");
            details.put("originalError", e);
            details.put("featureKey", featureKey);
            details.put("variableKey", variableKey);
            details.put("reason", Evaluation.REASON_ERROR);
            details.put("evaluation", evaluation);
            opts.getDiagnostics().error("Error during evaluation", details);
        }
        return evaluation;
    }

    /**
     * What an evaluation fails with, for whatever a module, a package or a condition throws:
     * an exception as it is, a stack overflow as the failure a dependency chain too deep gives,
     * and another error wrapped. The JVM's own failures, such as running out of memory, are
     * thrown on, since no evaluation can answer for them.
     */
    static Exception failureOf(Throwable thrown) {
        if (thrown instanceof StackOverflowError) {
            return new EvaluationSession.RequirementFailure(new IllegalStateException(
                "Evaluation dependency depth exceeded the available thread stack"));
        }
        throwIfJvmFailure(thrown);
        if (thrown instanceof Exception) return (Exception) thrown;
        return new IllegalStateException(String.valueOf(thrown), thrown);
    }

    /** Throws the JVM's own failures on, a stack overflow aside, which evaluations answer for. */
    static void throwIfJvmFailure(Throwable thrown) {
        if (thrown instanceof VirtualMachineError && !(thrown instanceof StackOverflowError)) throw (VirtualMachineError) thrown;
    }

    /** {@link #failureOf} as an unchecked exception, which a package's later conditions throw again. */
    static RuntimeException uncheckedFailureOf(Throwable thrown) {
        Exception failure = failureOf(thrown);
        return failure instanceof RuntimeException ? (RuntimeException) failure : new IllegalStateException(failure.getMessage(), failure);
    }

    /** How an evaluation was reached, from the options its call began with. */
    static String sourceOf(EvaluateOptions opts) {
        if (opts.getDependencyOf() != null) return ObserveEvaluationOptions.SOURCE_DEPENDENCY;
        return opts.isBulk() ? ObserveEvaluationOptions.SOURCE_BULK : ObserveEvaluationOptions.SOURCE_APPLICATION;
    }

    /**
     * Main evaluation function
     * @param options The evaluation options
     * @return The evaluation result
     */
    public static Evaluation evaluate(EvaluateOptions options) {
        String type = options.getType();
        String featureKey = options.getFeatureKey();
        String variableKey = options.getVariableKey();
        DiagnosticReporter diagnostics = options.getDiagnostics();

        Evaluation evaluation;

        if (options.isGlobalVariable()) {
            return evaluateGlobalVariable(options);
        }
            // root
            Evaluation flag;

            if (!Evaluation.TYPE_FLAG.equals(type)) {
                // needed by variation and variable evaluations
                // The flag check is part of the outer getter, not a new requester.
                flag = evaluate(options.copy().type(Evaluation.TYPE_FLAG));

                Evaluation disabledEvaluation = EvaluateDisabled.evaluateDisabled(options, flag);
                if (disabledEvaluation != null) {
                    return disabledEvaluation;
                }
            }

            // sticky
            Evaluation stickyEvaluation = EvaluateSticky.evaluateSticky(options);
            if (stickyEvaluation != null) {
                return stickyEvaluation;
            }

            // not found
            EvaluateNotFound.EvaluateNotFoundResult notFoundResult = EvaluateNotFound.evaluateNotFound(options);

            if (notFoundResult.getEvaluation() != null) {
                return notFoundResult.getEvaluation();
            }

            Feature feature = notFoundResult.getFeature();
            VariableSchema variableSchema = notFoundResult.getVariableSchema();

            // forced
            EvaluateForced.EvaluateForcedResult forcedResult = EvaluateForced.evaluate(options, feature, variableSchema);
            Force force = forcedResult.getForce();

            if (forcedResult.getEvaluation() != null) {
                return forcedResult.getEvaluation();
            }

            if (Evaluation.TYPE_FLAG.equals(type) && feature.hasConditions()
                    && !conditionsAreMatched(feature.getConditions(), options)) {
                return new Evaluation(type, featureKey, variableKey)
                    .reason(Evaluation.REASON_CONDITIONS_UNMET)
                    .conditions(feature.getConditions()).enabled(false);
            }

            // bucket
            EvaluateByBucketing.EvaluateByBucketingResult bucketingResult = EvaluateByBucketing.evaluateByBucketing(options, feature, variableSchema, force);
            String bucketKey = bucketingResult.getBucketKey();
            Integer bucketValue = bucketingResult.getBucketValue();

            if (bucketingResult.getEvaluation() != null) {
                return bucketingResult.getEvaluation();
            }

            if (Evaluation.TYPE_VARIABLE.equals(type) && variableSchema == null && variableKey != null
                    && feature.getVariablesSchema() != null) {
                variableSchema = feature.getVariablesSchema().get(variableKey);
            }
            if (Evaluation.TYPE_VARIABLE.equals(type) && variableSchema != null) {
                Evaluation variableDefaultEvaluation = new Evaluation()
                    .type(type)
                    .featureKey(featureKey)
                    .reason(Evaluation.REASON_VARIABLE_DEFAULT)
                    .bucketKey(bucketKey)
                    .bucketValue(bucketValue)
                    .variableKey(variableKey)
                    .variableSchema(variableSchema);
                if (variableSchema.hasDefaultValue()) {
                    variableDefaultEvaluation.variableValue(variableSchema.getDefaultValue());
                }
                return variableDefaultEvaluation;
            }

            // nothing matched
            evaluation = new Evaluation(type, featureKey, variableKey)
                .reason(Evaluation.REASON_NO_MATCH)
                .variableKey(variableKey)
                .bucketKey(bucketKey)
                .bucketValue(bucketValue)
                .enabled(false);

            if (diagnostics.receives(FeaturevisorLogLevel.DEBUG)) {
                Map<String, Object> details = new HashMap<>();
                details.put("featureKey", featureKey);
                details.put("bucketKey", bucketKey);
                details.put("bucketValue", bucketValue);
                diagnostics.debug("nothing matched", details);
            }
        return evaluation;
    }

    private static final class InvalidSelector extends RuntimeException {}

    static boolean conditionsAreMatched(Object expression, EvaluateOptions options) {
        try { return condition(expression, options); }
        catch (InvalidSelector error) { return false; }
    }

    /** Whether conditions read attributes alone, which the context answers with no dependency session. */
    static boolean attributeOnly(Object expression) {
        if (expression == Normalize.INVALID) return false;
        if (expression instanceof Condition) return true;
        if (expression instanceof List) {
            for (Object child : (List<?>) expression) if (!attributeOnly(child)) return false;
            return true;
        }
        if (!(expression instanceof Map)) return false;
        Map<?, ?> value = (Map<?, ?>) expression;
        // Attributes first, as most comparisons read them. Conditions reach here checked, so no
        // other kind sits beside an attribute. One whose other side reads a variable, a feature or
        // a package's reader needs the session.
        if (value.containsKey("attribute")) {
            Object from = value.get("valueFrom");
            return from == null || readsAttribute(from);
        }
        if (value.containsKey("variable") || value.containsKey("feature")) return false;
        for (String group : List.of("and", "or", "not")) {
            if (value.containsKey(group)) return value.get(group) instanceof List && attributeOnly(value.get(group));
        }
        return false;
    }

    /** Whether a {@code valueFrom} reads an attribute, which the context alone answers. */
    private static boolean readsAttribute(Object from) {
        return from instanceof Map && ((Map<?, ?>) from).get("attribute") instanceof String;
    }

    private static boolean condition(Object expression, EvaluateOptions options) {
        if (expression == Normalize.INVALID) throw new InvalidSelector();
        if ("*".equals(expression)) return true;
        if (expression instanceof String) {
            String key = (String) expression;
            Segment segment = options.getCurrentDatafile().getSegment(key);
            if (segment == null) return false;
            if (segment.getConditions() == Normalize.INVALID) throw new InvalidSelector();
            if (segment.isAttributeOnly()) return condition(segment.getConditions(), options);
            return options.getSession().segment(key, () -> condition(segment.getConditions(), options));
        }
        if (expression instanceof List) {
            List<?> entries = (List<?>) expression;
            if (entries.isEmpty()) return false;
            for (Object entry : entries) if (!condition(entry, options)) return false;
            return true;
        }
        if (expression instanceof Condition) {
            return options.getInstanceEvaluationDataProvider().allConditionsAreMatched(expression, options.getContext());
        }
        if (!(expression instanceof Map)) return false;
        Map<?, ?> value = (Map<?, ?>) expression;
        // Attributes first, as most comparisons read them, and those on both sides are answered
        // from the context with no dependency session. Conditions reach here checked, so no other
        // kind sits beside an attribute.
        if (value.containsKey("attribute")) {
            Object from = value.get("valueFrom");
            if (from == null || readsAttribute(from)) {
                return options.getInstanceEvaluationDataProvider().allConditionsAreMatched(expression, options.getContext());
            }
            try { return readsAreMatched(value, options); }
            catch (EvaluationSession.Cycle | EvaluationSession.RequirementFailure error) { throw error; }
            catch (RuntimeException error) { throw new EvaluationSession.RequirementFailure(error); }
        }
        if (value.containsKey("variable")) {
            try { return value.containsKey("valueFrom") ? readsAreMatched(value, options) : variableCondition(value, options); }
            catch (EvaluationSession.Cycle | EvaluationSession.RequirementFailure error) { throw error; }
            catch (RuntimeException error) { throw new EvaluationSession.RequirementFailure(error); }
        }
        if (value.containsKey("feature")) {
            if (!(value.get("feature") instanceof String)) return false;
            EvaluateOptions clean = options.copy().featureKey((String) value.get("feature"))
                .globalVariable(false).variableKey(null).defaultVariationValue(null)
                .defaultVariableValue(null, false).readers(null).key(null);
            boolean enabled = !value.containsKey("enabled") || Boolean.TRUE.equals(value.get("enabled"));
            if (Boolean.TRUE.equals(readDependency(clean.type(Evaluation.TYPE_FLAG))) != enabled) return false;
            return !value.containsKey("variation")
                || java.util.Objects.equals(value.get("variation"), readDependency(clean.copy().type(Evaluation.TYPE_VARIATION)));
        }
        // A leaf only a package knows, such as `input`, is read through the package's reader.
        Map<String, ConditionReader> readers = options.getReaders();
        if (readers != null && !readers.isEmpty()) {
            String kind = readerKey(value, readers);
            if (kind != null) return readerCondition(value, readers, kind, options);
        }
        for (String group : List.of("and", "or", "not")) {
            if (!value.containsKey(group)) continue;
            if (!(value.get(group) instanceof List) || ((List<?>) value.get(group)).isEmpty()) return false;
            boolean result = !"or".equals(group);
            for (Object child : (List<?>) value.get(group)) {
                boolean matched = condition(child, options);
                if ("or".equals(group) && matched) return true;
                if (!"or".equals(group) && !matched) { result = false; break; }
            }
            return "not".equals(group) ? !result : result;
        }
        return false;
    }

    /**
     * An attribute or a variable compared with what its {@code valueFrom} reads, with the safe
     * rule for a missing side. Nothing on the other side is read when the left side is missing,
     * since nothing can match, which saves a variable's evaluation.
     */
    private static boolean readsAreMatched(Map<?, ?> leaf, EvaluateOptions options) {
        Object left = read(leaf, options);
        Object other = left == ConditionReader.ABSENT ? ConditionReader.ABSENT : read(leaf.get("valueFrom"), options);
        return Conditions.readsAreMatched(left, other, operator(leaf));
    }

    /** A leaf's operator, or null for one this SDK does not know, which matches nothing. */
    private static Operator operator(Map<?, ?> leaf) {
        Object name = leaf.get("operator");
        return name instanceof String ? Operator.lookup((String) name) : null;
    }

    /**
     * What one side of a comparison reads: an attribute from the context, a key a package's
     * reader answers, or a global or a feature's variable through the dependency session with
     * its compiled path. {@link ConditionReader#ABSENT} when it reads nothing, as a variable with
     * no value does.
     */
    private static Object read(Object side, EvaluateOptions options) {
        if (!(side instanceof Map)) return ConditionReader.ABSENT;
        Map<?, ?> source = (Map<?, ?>) side;
        Object attribute = source.get("attribute");
        if (attribute instanceof String) return Conditions.readAttribute(options.getContext(), (String) attribute);
        Map<String, ConditionReader> readers = options.getReaders();
        if (readers != null && !readers.isEmpty()) {
            String name = readerKey(source, readers);
            if (name != null) return readers.get(name).read(String.valueOf(source.get(name)));
        }
        if (!(source.get("variable") instanceof String)) return ConditionReader.ABSENT;
        Object value = readVariable(source, options);
        return source.containsKey("path") ? atPath(value, source.get("path")) : value;
    }

    /**
     * The first of a package's readers whose key a leaf or a source has, or null. The unknown
     * check leaves one reader's key per leaf, so walking the readers, of which there are few,
     * finds it without walking every key of the leaf.
     */
    private static String readerKey(Map<?, ?> map, Map<String, ConditionReader> readers) {
        for (String name : readers.keySet()) {
            if (name != null && map.containsKey(name)) return name;
        }
        return null;
    }

    /** A leaf a package's reader answers, compared with a value or what its {@code valueFrom} reads. */
    private static boolean readerCondition(Map<?, ?> leaf, Map<String, ConditionReader> readers, String kind,
            EvaluateOptions options) {
        Operator operator = operator(leaf);
        if (operator == null) return false;
        Object read = readers.get(kind).read(String.valueOf(leaf.get(kind)));
        boolean present = read != ConditionReader.ABSENT;
        String regexFlags = leaf.get("regexFlags") instanceof String ? (String) leaf.get("regexFlags") : "";
        Conditions.GetRegex getRegex = options.getInstanceEvaluationDataProvider().regexes();
        // `value` is always a value. `valueFrom` reads the other side, such as another input.
        if (!leaf.containsKey("valueFrom")) {
            return Conditions.valueIsMatched(present ? read : null, present, operator, leaf.get("value"),
                leaf.containsKey("value"), regexFlags, getRegex);
        }
        Object from = leaf.get("valueFrom");
        String other = from instanceof Map ? readerKey((Map<?, ?>) from, readers) : null;
        // An attribute, a variable or a feature's variable is read as any comparison reads them,
        // with the safe rule for a missing side.
        if (other == null) {
            Object compared;
            try { compared = present ? read(from, options) : ConditionReader.ABSENT; }
            catch (EvaluationSession.Cycle | EvaluationSession.RequirementFailure error) { throw error; }
            catch (RuntimeException error) { throw new EvaluationSession.RequirementFailure(error); }
            return Conditions.readsAreMatched(read, compared, operator);
        }
        // Two of a package's reads keep the answers they have had since 4.14. A pattern read from
        // a value is one nobody reviewed, so it never runs.
        if (operator == Operator.MATCHES || operator == Operator.NOT_MATCHES) return false;
        Object compared = readers.get(other).read(String.valueOf(((Map<?, ?>) from).get(other)));
        boolean hasCompared = compared != ConditionReader.ABSENT;
        return Conditions.valueIsMatched(present ? read : null, present, operator, hasCompared ? compared : null,
            hasCompared, regexFlags, getRegex);
    }

    /** A variable comparison with a literal {@code value}. */
    private static boolean variableCondition(Map<?, ?> map, EvaluateOptions options) {
        if (!(map.get("variable") instanceof String)) return false;
        Object value = readVariable(map, options);
        Object path = map.get("path");
        if (path != null || map.containsKey("path")) value = atPath(value, path);
        // A variable with no value has always compared as null with a literal when read whole,
        // with no path or an empty one. Through a path into it, it is missing.
        boolean whole = !(path instanceof List) || ((List<?>) path).isEmpty();
        if (value == ConditionReader.ABSENT && whole) value = null;
        Operator operator = operator(map);
        if (operator == null) return false;
        String regexFlags = map.get("regexFlags") instanceof String ? (String) map.get("regexFlags") : "";
        boolean present = value != ConditionReader.ABSENT;
        return Conditions.valueIsMatched(present ? value : null, present, operator, map.get("value"), regexFlags,
            options.getInstanceEvaluationDataProvider().regexes());
    }

    /**
     * A global variable, or a feature's when {@code feature} names one, read through the getter
     * as a dependency, or {@link ConditionReader#ABSENT} when it has no value. The variable is
     * evaluated as itself, never with a package's key or readers.
     */
    private static Object readVariable(Map<?, ?> source, EvaluateOptions options) {
        String variableKey = (String) source.get("variable");
        Object featureValue = source.get("feature");
        EvaluateOptions clean = options.copy()
            .defaultVariableValue(null, false)
            .defaultVariationValue(null)
            .type(Evaluation.TYPE_VARIABLE)
            .variableKey(variableKey)
            .readers(null)
            .key(null);
        if (featureValue instanceof String) {
            return readDependency(clean.featureKey((String) featureValue).globalVariable(false));
        }
        return readDependency(clean.featureKey(null).globalVariable(true));
    }

    /**
     * The value at a compiled path, or {@link ConditionReader#ABSENT} when a part is missing.
     * Text parts address own object properties, and a canonical decimal or {@code length}
     * addresses a list, as JavaScript reads them.
     */
    private static Object atPath(Object value, Object pathValue) {
        if (!(pathValue instanceof List)) throw new IllegalArgumentException("Variable requirement path must be compiled");
        for (Object part : (List<?>) pathValue) {
            if (!(part instanceof String) && !(part instanceof Number)) {
                throw new IllegalArgumentException("Variable requirement path must be compiled");
            }
            if (part instanceof String && List.of("__proto__", "prototype", "constructor").contains(part)) {
                throw new IllegalArgumentException("Unsafe variable requirement path");
            }
            if (part instanceof Number) {
                double numeric = ((Number) part).doubleValue();
                if (!(value instanceof List) || numeric < 0 || numeric != Math.rint(numeric)
                        || numeric > Integer.MAX_VALUE || (int) numeric >= ((List<?>) value).size()) {
                    return ConditionReader.ABSENT;
                }
                value = ((List<?>) value).get((int) numeric);
            } else {
                String key = (String) part;
                if (value instanceof List) {
                    if ("length".equals(key)) {
                        value = ((List<?>) value).size();
                    } else {
                        Integer index = arrayPropertyIndex(key);
                        if (index == null || index >= ((List<?>) value).size()) return ConditionReader.ABSENT;
                        value = ((List<?>) value).get(index);
                    }
                } else if (!(value instanceof Map) || !((Map<?, ?>) value).containsKey(key)) {
                    return ConditionReader.ABSENT;
                } else {
                    value = ((Map<?, ?>) value).get(key);
                }
            }
        }
        return value;
    }

    private static Integer arrayPropertyIndex(String key) {
        if (key.isEmpty() || (key.length() > 1 && key.charAt(0) == '0')) return null;
        for (int index = 0; index < key.length(); index++) {
            if (key.charAt(index) < '0' || key.charAt(index) > '9') return null;
        }
        try {
            long value = Long.parseLong(key);
            return value <= Integer.MAX_VALUE ? (int) value : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static Object readDependency(EvaluateOptions requested) {
        return readDependency(requested, "condition");
    }

    private static Object readDependency(EvaluateOptions requested, String purpose) {
        requested.setDependencyPurpose(purpose);
        // Keep the active getter's snapshot, but refresh each new dependency read.
        requested.refreshDatafile();
        requested.refreshSticky();
        EvaluationSession session = requested.getSession();
        DependencyOf parent = session.current();
        return session.read(requested, () -> {
            requested.setDependencyOf(parent);
            Evaluation evaluation = evaluateWithModules(requested);
            switch (requested.getType()) {
                case Evaluation.TYPE_FLAG: return Boolean.TRUE.equals(evaluation.getEnabled());
                case Evaluation.TYPE_VARIATION:
                    return evaluation.getVariationValue() != null ? evaluation.getVariationValue()
                        : evaluation.getVariation() != null ? evaluation.getVariation().getValue() : null;
                case Evaluation.TYPE_VARIABLE:
                    // Compositions hold null for a variable with no value. A comparison reads it as missing.
                    if (!evaluation.hasVariableValue()) return "composition".equals(purpose) ? null : ConditionReader.ABSENT;
                    return normalizeGetterValue(evaluation, requested.getDiagnostics());
                default: return null;
            }
        });
    }

    static Object normalizeGetterValue(Evaluation evaluation, DiagnosticReporter diagnostics) {
        Object value = evaluation.getVariableValue();
        boolean json = evaluation.getVariableSchema() != null
            && evaluation.getVariableSchema().getType() == VariableType.JSON;
        if (!json && evaluation.getVariable() != null) json = evaluation.getVariable().getType() == VariableType.JSON;
        if (json && value instanceof String && (evaluation.getVariable() == null || evaluation.getVariable().getCompose() == null)) {
            try { return OBJECT_MAPPER.readValue((String) value, Object.class); }
            catch (Exception error) {
                Map<String, Object> details = new HashMap<>();
                details.put("code", "evaluation_error");
                details.put("originalError", error);
                details.put("variableKey", evaluation.getVariableKey());
                if (evaluation.getFeatureKey() != null) details.put("featureKey", evaluation.getFeatureKey());
                diagnostics.error("getVariable failed", details);
                return null;
            }
        }
        return value;
    }

    static boolean variableOverrideIsMatched(VariableOverride override, EvaluateOptions options) {
        return conditionsAreMatched(override.getConditions(), options);
    }

    private static Evaluation evaluateGlobalVariable(EvaluateOptions options) {
        String key = options.getVariableKey();
        GlobalVariable variable = options.getInstanceEvaluationDataProvider().getGlobalVariable(key);
        if (options.getStickyVariables() != null && options.getStickyVariables().containsKey(key)) {
            return new Evaluation(Evaluation.TYPE_VARIABLE, null, key)
                .reason(Evaluation.REASON_STICKY).variableKey(key)
                .variableValue(options.getStickyVariables().get(key)).variable(variable);
        }
        if (variable == null) {
            return new Evaluation(Evaluation.TYPE_VARIABLE, null, key)
                .reason(Evaluation.REASON_VARIABLE_NOT_FOUND).variableKey(key);
        }
        boolean composed = variable.getCompose() != null;
        if (variable.hasConditions() && !conditionsAreMatched(variable.getConditions(), options)) {
            boolean useDefault = !composed && Boolean.TRUE.equals(variable.getUseDefaultWhenDisabled());
            Evaluation evaluation = new Evaluation(Evaluation.TYPE_VARIABLE, null, key)
                .reason(Evaluation.REASON_CONDITIONS_UNMET).conditions(variable.getConditions())
                .variableKey(key).variable(variable);
            if (useDefault ? variable.hasDefaultValue() : variable.hasDisabledValue()) {
                evaluation.variableValue(useDefault ? variable.getDefaultValue() : variable.getDisabledValue());
            } else if (composed) evaluation.variableValue(null);
            return freshMap(evaluation, variable);
        }
        Object initial = composed ? compose(variable.getCompose(), options) : variable.getDefaultValue();
        List<VariableOverride> program = variable.getOverrideProgram();
        List<VariableOverride> overrides = program != null ? program : variable.getOverrides();
        if (overrides != null) {
            Object accumulated = initial;
            List<List<String>> appliedPaths = program != null ? new ArrayList<>() : null;
            Evaluation matchedEvaluation = null;
            for (int index = 0; index < overrides.size();) {
                VariableOverride override = overrides.get(index);
                if (variableOverrideIsMatched(override, options)) {
                    if (program != null) {
                        accumulated = VariableMutations.apply(accumulated, override.getOperations());
                        appliedPaths.add(override.getKeyPath() != null ? override.getKeyPath() : List.of(override.getKey()));
                    }
                    matchedEvaluation = new Evaluation(Evaluation.TYPE_VARIABLE, null, key)
                        .reason(Evaluation.REASON_VARIABLE_OVERRIDE_RULE).variableKey(key).variable(variable)
                        .variableValue(program != null ? accumulated : override.getValue()).variableOverrideIndex(index)
                        .variableOverrideKey(override.getKey()).variableOverridePath(override.getKeyPath());
                    if (program != null) matchedEvaluation.variableOverridePaths(new ArrayList<>(appliedPaths));
                    if (program == null) return freshMap(matchedEvaluation, variable);
                }
                boolean matched = matchedEvaluation != null && matchedEvaluation.getVariableOverrideIndex() == index;
                int next = program == null ? index + 1
                    : matched ? valueOrInvalid(override.getOnMatch()) : valueOrInvalid(override.getOnMiss());
                if (program != null && (next <= index || next > overrides.size())) {
                    throw new IllegalArgumentException("Invalid variable override program jump");
                }
                index = next;
            }
            if (matchedEvaluation != null) return freshMap(matchedEvaluation, variable);
        }
        Evaluation evaluation = new Evaluation(Evaluation.TYPE_VARIABLE, null, key)
            .reason(Evaluation.REASON_VARIABLE_DEFAULT).variableKey(key).variable(variable);
        if (composed) evaluation.reason(Evaluation.REASON_VARIABLE_COMPOSED).variableValue(initial);
        else if (variable.hasDefaultValue()) evaluation.variableValue(variable.getDefaultValue());
        return evaluation;
    }

    private static Evaluation freshMap(Evaluation result, GlobalVariable variable) {
        if (variable.getCompose() instanceof List && result.getVariableValue() instanceof Map) {
            result.variableValue(new java.util.LinkedHashMap<>((Map<?, ?>) result.getVariableValue()));
        }
        return result;
    }

    /**
     * A composition that cannot be read fails whoever reads the variable, as a dependency failure
     * does, reported once by the call that started the session, as in JavaScript.
     */
    private static EvaluationSession.RequirementFailure invalidComposition(String message) {
        return new EvaluationSession.RequirementFailure(new IllegalArgumentException(message));
    }

    private static Object compose(Object expression, EvaluateOptions options) {
        EvaluateOptions clean = options.copy().featureKey(null).variableKey(null)
            .defaultVariableValue(null, false).defaultVariationValue(null);
        if (expression instanceof String && !((String) expression).isEmpty()) {
            return readDependency(clean.type(Evaluation.TYPE_VARIABLE).variableKey((String) expression).globalVariable(true), "composition");
        }
        if (!(expression instanceof List) || ((List<?>) expression).isEmpty()) {
            throw invalidComposition("Invalid composition");
        }
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        for (Object member : (List<?>) expression) {
            if (!(member instanceof Map)) throw invalidComposition("Invalid composition reference");
            Map<?, ?> entry = (Map<?, ?>) member;
            Object key = entry.get("key");
            if (!(key instanceof String) || ((String) key).isEmpty()
                    || List.of("__proto__", "constructor", "prototype").contains(key)) {
                throw invalidComposition("Invalid composition property");
            }
            EvaluateOptions source = clean.copy();
            if (entry.get("variable") instanceof String) {
                source.type(Evaluation.TYPE_VARIABLE).variableKey((String) entry.get("variable"));
                source.globalVariable(!(entry.get("feature") instanceof String));
                source.featureKey((String) entry.get("feature"));
            } else if (entry.get("feature") instanceof String) {
                source.featureKey((String) entry.get("feature")).globalVariable(false)
                    .type(Boolean.TRUE.equals(entry.get("variation")) ? Evaluation.TYPE_VARIATION : Evaluation.TYPE_FLAG);
            } else throw invalidComposition("Invalid composition reference");
            result.put((String) key, readDependency(source, "composition"));
        }
        return result;
    }

    private static int valueOrInvalid(Object value) {
        if (!(value instanceof Number)) return -1;
        double number = ((Number) value).doubleValue();
        if (!Double.isFinite(number) || number != Math.rint(number)
                || number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) return -1;
        return (int) number;
    }
}

package com.featurevisor.sdk;

import static com.featurevisor.sdk.ConditionTesting.JSON;
import static com.featurevisor.sdk.ConditionTesting.codes;
import static com.featurevisor.sdk.ConditionTesting.create;
import static com.featurevisor.sdk.ConditionTesting.datafile;
import static com.featurevisor.sdk.ConditionTesting.flag;
import static com.featurevisor.sdk.ConditionTesting.leaf;
import static com.featurevisor.sdk.ConditionTesting.rule;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * Comparisons that read their other side through {@code valueFrom}, beyond what
 * conditions-value-from.json and sdk-package-conditions.json pin: what is read and how often,
 * and how failures surface.
 */
class ValueFromTest {
    @Test
    void theOtherSideIsReadOncePerEvaluationAndNotAtAllWhenTheLeftSideIsMissing() throws Exception {
        Map<String, Object> closed = Map.of("bucketBy", "userId",
            "variablesSchema", Map.of("threshold", Map.of("type", "integer", "defaultValue", 4000)),
            "traffic", List.of(Map.of("key", "everyone", "conditions", "*", "percentage", 0)));
        Map<String, Object> fromClosed = Map.of("feature", "closed", "variable", "threshold");
        Map<String, Object> features = Map.of(
            "closed", closed,
            // A disabled feature's variable has no value, so both reads find the other side missing.
            "subject", flag(List.of(leaf("cartTotal", "notEquals", fromClosed), leaf("itemTotal", "notEquals", fromClosed))),
            "threshold", flag(leaf("cartTotal", "lessThan", Map.of("variable", "freeShippingThreshold"))));
        Map<String, Object> variables = Map.of("freeShippingThreshold", Map.of("type", "integer", "defaultValue", 5000));
        List<String> reads = new ArrayList<>();
        List<String> purposes = new ArrayList<>();
        FeaturevisorModule observer = new FeaturevisorModule("observer").beforeEvaluation(options -> {
            if ("variable".equals(options.getType())) {
                reads.add(options.getFeatureKey() == null ? options.getVariableKey()
                    : options.getFeatureKey() + "." + options.getVariableKey());
                DependencyOf parent = options.getDependencyOf();
                purposes.add(parent.getType() + " " + parent.getFeatureKey() + " " + options.getDependencyPurpose());
            }
            return options;
        });
        List<FeaturevisorDiagnostic> diagnostics = new ArrayList<>();
        Featurevisor f = create(datafile(Map.of(), features, variables), diagnostics, observer);
        try {
            // A variable with no value, read by two comparisons, is evaluated once, and missing both times.
            assertTrue(f.isEnabled("subject", Map.of("userId", "user-1", "cartTotal", 4500, "itemTotal", 10)));
            assertEquals(List.of("closed.threshold"), reads);
            assertEquals(List.of("flag subject condition"), purposes);

            reads.clear();
            purposes.clear();
            // Nothing matches a missing left side, so the variable is never evaluated.
            assertFalse(f.isEnabled("threshold", Map.of("userId", "user-1")));
            assertEquals(List.of(), reads);
            assertTrue(f.isEnabled("threshold", Map.of("userId", "user-1", "cartTotal", 4500)));
            assertEquals(List.of("freeShippingThreshold"), reads);
            assertEquals(List.of("flag threshold condition"), purposes);
            assertEquals(List.of(), diagnostics);
        } finally {
            f.close();
        }
    }

    @Test
    void aSegmentKeepsWhetherItsConditionsReadAttributesAlone() throws Exception {
        Map<String, Object> dutch = Map.of("attribute", "country", "operator", "equals", "value", "nl");
        Map<String, Object> segments = Map.of(
            "grouped", Map.of("conditions", List.of(Map.of("or", List.of(dutch,
                Map.of("not", List.of(Map.of("attribute", "device", "operator", "equals", "value", "desktop"))))))),
            "twoAttributes", Map.of("conditions", List.of(leaf("shippingCountry", "equals", Map.of("attribute", "billingCountry")))),
            "readsVariable", Map.of("conditions", List.of(leaf("cartTotal", "greaterThanOrEquals", Map.of("variable", "threshold")))),
            "variable", Map.of("conditions", List.of(Map.of("variable", "threshold", "operator", "equals", "value", 3000))),
            "feature", Map.of("conditions", List.of(dutch, Map.of("feature", "subject"))));
        Map<String, Object> variables = Map.of("threshold", Map.of("type", "integer", "defaultValue", 3000));
        Map<String, Object> features = Map.of("subject", flag("readsVariable"));
        List<FeaturevisorDiagnostic> diagnostics = new ArrayList<>();
        Featurevisor f = create(datafile(segments, features, variables), diagnostics);
        try {
            assertTrue(f.getSegment("grouped").isAttributeOnly());
            assertTrue(f.getSegment("twoAttributes").isAttributeOnly());
            assertFalse(f.getSegment("readsVariable").isAttributeOnly());
            assertFalse(f.getSegment("variable").isAttributeOnly());
            assertFalse(f.getSegment("feature").isAttributeOnly());
            // Kept beside the segment, never written with it.
            assertFalse(JSON.writeValueAsString(f.getSegment("grouped")).contains("attributeOnly"));
            // A segment that reads a variable still reads it, through the dependency session.
            assertTrue(f.isEnabled("subject", Map.of("userId", "user-1", "cartTotal", 3000)));
            assertFalse(f.isEnabled("subject", Map.of("userId", "user-1", "cartTotal", 2999)));
            assertEquals(List.of(), diagnostics);
        } finally {
            f.close();
        }
    }

    @Test
    void aVariableComparedWithALiteralKeepsComparingNoValueAsNull() throws Exception {
        Map<String, Object> closed = Map.of("bucketBy", "userId",
            "variablesSchema", Map.of(
                "threshold", Map.of("type", "integer", "defaultValue", 4000),
                "limits", Map.of("type", "object", "defaultValue", Map.of("threshold", 4000))),
            "traffic", List.of(Map.of("key", "everyone", "conditions", "*", "percentage", 0)));
        Map<String, Object> features = Map.of(
            "closed", closed,
            "isNull", flag(Map.of("feature", "closed", "variable", "threshold", "operator", "isNull")),
            "throughPath", flag(Map.of("feature", "closed", "variable", "limits", "path", List.of("threshold"),
                "operator", "notExists")),
            "asOtherSide", flag(leaf("cartTotal", "equals", Map.of("feature", "closed", "variable", "threshold"))));
        List<FeaturevisorDiagnostic> diagnostics = new ArrayList<>();
        Featurevisor f = create(datafile(Map.of(), features, Map.of()), diagnostics);
        try {
            Map<String, Object> context = new HashMap<>();
            context.put("userId", "user-1");
            context.put("cartTotal", null);
            assertTrue(f.isEnabled("isNull", context));
            assertTrue(f.isEnabled("throughPath", context));
            // As the other side of a comparison it is missing, which a present null does not equal.
            assertFalse(f.isEnabled("asOtherSide", context));
        } finally {
            f.close();
        }
    }

    @Test
    void aStackOverflowReadingTheOtherSideFailsTheCallWithoutCachingAnything() throws Exception {
        Map<String, Object> features = Map.of("subject", Map.of("bucketBy", "userId", "traffic", List.of(
            rule("subject", Map.of("not", List.of(leaf("cartTotal", "greaterThan", Map.of("variable", "threshold"))))))));
        Map<String, Object> variables = Map.of("threshold", Map.of("type", "integer", "defaultValue", 5000));
        AtomicBoolean overflow = new AtomicBoolean(true);
        // Overflow where a deep chain would, as the variable is read, on every platform.
        FeaturevisorModule module = new FeaturevisorModule("overflow").beforeEvaluation(options -> {
            if (overflow.get() && "threshold".equals(options.getVariableKey())) throw new StackOverflowError();
            return options;
        });
        List<FeaturevisorDiagnostic> diagnostics = new ArrayList<>();
        Featurevisor f = create(datafile(Map.of(), features, variables), diagnostics, module);
        AtomicReference<FeaturevisorModuleApi> api = new AtomicReference<>();
        f.addModule(new FeaturevisorModule("@featurevisor/schemas").setup(api::set));
        try {
            Map<String, Object> context = Map.of("userId", "user-1", "cartTotal", 10);
            // Not cannot turn the failure into a match, and the call reports it once.
            Evaluation failed = f.evaluateFlag("subject", context);
            assertEquals(Evaluation.REASON_ERROR, failed.getReason());
            assertEquals(List.of("evaluation_error"), codes(diagnostics));

            // A package's conditions fail the same way, reported as matchConditions failing.
            Object packageConditions = Map.of("not", List.of(Map.of("input", "guests", "operator", "greaterThan",
                "valueFrom", Map.of("variable", "threshold"))));
            Map<String, ConditionReader> readers = Map.of("input", path -> 10);
            java.util.function.Supplier<Boolean> booking = () -> api.get().evaluate(
                new PackageEvaluationRequest("schema", "booking"), scope -> scope.matchConditions(packageConditions, readers));
            assertFalse(booking.get());
            assertEquals(List.of("evaluation_error", "evaluation_error"), codes(diagnostics));

            // Once the stack is back, the same conditions answer: nothing was cached as invalid.
            overflow.set(false);
            assertTrue(f.isEnabled("subject", context));
            assertTrue(booking.get());
            assertEquals(2, diagnostics.size());
        } finally {
            f.close();
        }
    }

    @Test
    void aReaderComparedWithNothingIsNeitherIncludedNorLeftOut() throws Exception {
        List<FeaturevisorDiagnostic> diagnostics = new ArrayList<>();
        Featurevisor f = create(datafile(Map.of(), Map.of(), Map.of()), diagnostics);
        AtomicReference<FeaturevisorModuleApi> api = new AtomicReference<>();
        f.addModule(new FeaturevisorModule("@featurevisor/schemas").setup(api::set));
        try {
            Map<String, Object> input = new HashMap<>();
            input.put("withNull", java.util.Arrays.asList((Object) null));
            input.put("withOne", List.of(1));
            input.put("nothing", null);
            MatchConditionsOptions readers = new MatchConditionsOptions()
                .reader("input", path -> input.containsKey(path) ? input.get(path) : ConditionReader.ABSENT);
            // JavaScript compares a leaf without a value with undefined, which no list holds or leaves out.
            assertFalse(api.get().matchConditions(Map.of("input", "withNull", "operator", "includes"), Map.of(), readers));
            assertFalse(api.get().matchConditions(Map.of("input", "withOne", "operator", "notIncludes"), Map.of(), readers));
            assertFalse(api.get().matchConditions(Map.of("input", "withNull", "operator", "includes",
                "valueFrom", Map.of("input", "missing")), Map.of(), readers));
            assertFalse(api.get().matchConditions(Map.of("input", "withOne", "operator", "notIncludes",
                "valueFrom", Map.of("input", "missing")), Map.of(), readers));
            // A null that is read is a value, which a list can hold.
            assertTrue(api.get().matchConditions(Map.of("input", "withNull", "operator", "includes",
                "valueFrom", Map.of("input", "nothing")), Map.of(), readers));
            assertEquals(List.of(), diagnostics);
        } finally {
            f.close();
        }
    }

    @Test
    void theContextMatcherComparesTwoAttributesAndNothingElse() throws Exception {
        Condition abroad = new Condition("shippingCountry", Operator.NOT_EQUALS);
        abroad.setValueFrom(Map.of("attribute", "billingCountry"));
        assertTrue(Conditions.allConditionsAreMatched(abroad, Map.of("shippingCountry", "nl", "billingCountry", "de")));
        assertFalse(Conditions.allConditionsAreMatched(abroad, Map.of("shippingCountry", "nl", "billingCountry", "nl")));
        // Only the other side missing: a negative operator matches. The left side missing: nothing does.
        assertTrue(Conditions.allConditionsAreMatched(abroad, Map.of("shippingCountry", "nl")));
        assertFalse(Conditions.allConditionsAreMatched(abroad, Map.of("billingCountry", "nl")));
        assertFalse(Conditions.allConditionsAreMatched(abroad, Map.of()));

        // Decoded from JSON, the typed condition keeps its valueFrom, and dotted paths read into objects.
        Condition nested = JSON.readValue("{\"attribute\":\"order.total\",\"operator\":\"lessThan\","
            + "\"valueFrom\":{\"attribute\":\"limits.total\"}}", Condition.class);
        assertTrue(Conditions.allConditionsAreMatched(nested,
            Map.of("order", Map.of("total", 10), "limits", Map.of("total", 20))));

        // A context alone cannot read a variable, so such a comparison does not match here.
        assertFalse(Conditions.allConditionsAreMatched(
            Map.of("attribute", "cartTotal", "operator", "lessThan", "valueFrom", Map.of("variable", "threshold")),
            Map.of("cartTotal", 10)));
        assertFalse(Conditions.allConditionsAreMatched(
            Map.of("attribute", "cartTotal", "operator", "notEquals", "valueFrom", "threshold"),
            Map.of("cartTotal", 10)));
    }

    @Test
    void aChildsMergedContextFeedsEitherSideOfAComparison() throws Exception {
        Map<String, Object> threshold = Map.of("type", "integer", "defaultValue", 5000,
            "overrides", List.of(Map.of("key", "nl", "value", 4000,
                "conditions", Map.of("attribute", "country", "operator", "equals", "value", "nl"))));
        Map<String, Object> features = Map.of(
            "abroad", flag(leaf("shippingCountry", "notEquals", Map.of("attribute", "billingCountry"))),
            "freeShipping", flag(leaf("cartTotal", "greaterThanOrEquals", Map.of("variable", "threshold"))),
            "underThreshold", flag(Map.of("variable", "threshold", "operator", "lessThanOrEquals",
                "valueFrom", Map.of("attribute", "cartTotal"))));
        List<FeaturevisorDiagnostic> diagnostics = new ArrayList<>();
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile(Map.of(), features, Map.of("threshold", threshold)))
            .context(Map.of("userId", "user-1", "billingCountry", "nl", "country", "nl"))
            .logLevel(FeaturevisorLogLevel.WARN)
            .onDiagnostic(diagnostics::add));
        try {
            // The parent's context gives one side, the child's the other.
            ChildInstance child = f.spawn(Map.of("shippingCountry", "de", "cartTotal", 4500));
            assertTrue(child.isEnabled("abroad"));
            assertFalse(child.isEnabled("abroad", Map.of("shippingCountry", "nl")));
            assertFalse(f.isEnabled("abroad"));
            // The variable is evaluated with the child's merged context too, so the Dutch override applies.
            assertTrue(child.isEnabled("freeShipping"));
            assertTrue(child.isEnabled("underThreshold"));
            assertFalse(child.isEnabled("freeShipping", Map.of("country", "de")));
            assertFalse(child.isEnabled("underThreshold", Map.of("country", "de")));
            assertEquals(List.of(), codes(diagnostics));
        } finally {
            f.close();
        }
    }

    @Test
    void readsAndPackageChecksHoldUpUnderConcurrentUpdates() throws Exception {
        Map<String, Object> features = Map.of(
            "freeShipping", flag(leaf("cartTotal", "greaterThanOrEquals", Map.of("variable", "threshold"))));
        String low = datafile(Map.of(), features, Map.of("threshold", Map.of("type", "integer", "defaultValue", 3000)));
        String high = datafile(Map.of(), features, Map.of("threshold", Map.of("type", "integer", "defaultValue", 5000)))
            .replace("\"revision\":\"1\"", "\"revision\":\"2\"");
        List<FeaturevisorDiagnostic> diagnostics = new ArrayList<>();
        Featurevisor f = create(low, diagnostics);
        AtomicReference<FeaturevisorModuleApi> api = new AtomicReference<>();
        f.addModule(new FeaturevisorModule("@featurevisor/schemas").setup(api::set));
        Object known = Map.of("input", "guests", "operator", "lessThan", "valueFrom", Map.of("variable", "threshold"));
        Object unknown = Map.of("input", "guests", "operator", "lessThan", "valueFrom", Map.of("session", "threshold"));
        MatchConditionsOptions readers = new MatchConditionsOptions().type("schema").key("booking").reader("input", path -> 10);
        int updates = 200;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(5);
        try {
            List<java.util.concurrent.Future<?>> work = new ArrayList<>();
            work.add(pool.submit(() -> {
                for (int index = 0; index < updates; index++) f.setDatafile(index % 2 == 0 ? high : low, true);
                return null;
            }));
            for (int thread = 0; thread < 4; thread++) {
                work.add(pool.submit(() -> {
                    for (int index = 0; index < 2000; index++) {
                        // 4000 against a threshold of 3000 or 5000: either answer, never a failure.
                        f.isEnabled("freeShipping", Map.of("userId", "user-1", "cartTotal", 4000));
                        assertTrue(api.get().matchConditions(known, Map.of(), readers));
                        assertFalse(api.get().matchConditions(unknown, Map.of(), readers));
                    }
                    return null;
                }));
            }
            for (java.util.concurrent.Future<?> future : work) future.get(60, java.util.concurrent.TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            f.close();
        }
        List<String> codes = codes(diagnostics);
        // Nothing failed, and each datafile reported the unknown conditions at most once.
        assertTrue(codes.stream().allMatch(Supported.CODE::equals), codes::toString);
        assertTrue(codes.size() >= 1 && codes.size() <= updates + 1, codes::toString);
    }

    @Test
    void operatorsThatTakeNoValueNeverCompareWithARead() throws Exception {
        List<FeaturevisorDiagnostic> diagnostics = new ArrayList<>();
        Featurevisor f = create(datafile(Map.of(), Map.of(), Map.of()), diagnostics);
        AtomicReference<FeaturevisorModuleApi> api = new AtomicReference<>();
        f.addModule(new FeaturevisorModule("@featurevisor/schemas").setup(api::set));
        MatchConditionsOptions readers = new MatchConditionsOptions().reader("input", path -> "");
        Map<String, Object> context = Map.of("left", "", "right", "");
        try {
            for (String operator : List.of("exists", "notExists", "isNull", "notNull", "empty", "notEmpty")) {
                // Hand written beside valueFrom, which lint refuses, they never match, as patterns do not.
                assertFalse(Conditions.allConditionsAreMatched(
                    leaf("left", operator, Map.of("attribute", "right")), context), operator);
                assertFalse(api.get().matchConditions(Map.of("input", "left", "operator", operator,
                    "valueFrom", Map.of("attribute", "right")), context, readers), operator);
                assertFalse(api.get().matchConditions(Map.of("attribute", "left", "operator", operator,
                    "valueFrom", Map.of("input", "right")), context, readers), operator);
            }
            // Two of a package's reads keep their 4.14 answers.
            assertTrue(api.get().matchConditions(Map.of("input", "left", "operator", "exists",
                "valueFrom", Map.of("input", "right")), context, readers));
            assertTrue(api.get().matchConditions(Map.of("input", "left", "operator", "empty",
                "valueFrom", Map.of("input", "right")), context, readers));
            assertEquals(List.of(), codes(diagnostics));
        } finally {
            f.close();
        }
    }
}

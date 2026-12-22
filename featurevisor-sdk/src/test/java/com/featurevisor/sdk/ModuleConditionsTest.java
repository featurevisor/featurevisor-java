package com.featurevisor.sdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** matchConditions on the module API, as the JavaScript SDK's moduleConditions.spec.ts pins it. */
class ModuleConditionsTest {
    private static final String DATAFILE = "{\"schemaVersion\":\"4\",\"revision\":\"1\","
        + "\"segments\":{"
        + "\"dutch\":{\"hash\":\"d1\",\"conditions\":[{\"attribute\":\"country\",\"operator\":\"equals\",\"value\":\"nl\"}]},"
        + "\"payingDutch\":{\"hash\":\"p1\",\"conditions\":{\"and\":[\"dutch\",{\"feature\":\"paid\"}]}}},"
        + "\"features\":{\"paid\":{\"hash\":\"f1\",\"bucketBy\":\"userId\","
        + "\"traffic\":[{\"key\":\"everyone\",\"conditions\":\"*\",\"percentage\":100000}]}},"
        + "\"variables\":{}}";

    private final List<String> diagnostics = new ArrayList<>();

    private FeaturevisorModuleApi setup(FeaturevisorModule... modules) {
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(DATAFILE)
            .logLevel(FeaturevisorLogLevel.ERROR)
            .context(Map.of("country", "nl"))
            .onDiagnostic(diagnostic -> diagnostics.add(diagnostic.getCode())));
        for (FeaturevisorModule module : modules) f.addModule(module);
        AtomicReference<FeaturevisorModuleApi> api = new AtomicReference<>();
        f.addModule(new FeaturevisorModule("@featurevisor/schemas").setup(api::set));
        return api.get();
    }

    private static Map<String, Object> leaf(String input, String operator, Object value) {
        Map<String, Object> leaf = new HashMap<>();
        leaf.put("input", input);
        leaf.put("operator", operator);
        leaf.put("value", value);
        return leaf;
    }

    @Test
    void answersAttributesSegmentsAndFeatureLeavesWithTheInstancesEngine() {
        FeaturevisorModuleApi api = setup();
        assertTrue(api.matchConditions("*", Map.of()));
        assertTrue(api.matchConditions(List.of(Map.of("attribute", "country", "operator", "equals", "value", "nl")), Map.of()));
        assertFalse(api.matchConditions("dutch", Map.of("country", "de")));
        assertTrue(api.matchConditions("payingDutch", Map.of()));
        assertFalse(api.matchConditions(Map.of("not", List.of(Map.of("feature", "paid"))), Map.of()));
        // Conditions as JSON text, as Core writes them by default.
        assertTrue(api.matchConditions("[\"dutch\"]", Map.of()));
        assertTrue(diagnostics.isEmpty());
    }

    @Test
    void readsLeavesOnlyThePackageKnowsThroughItsReaders() {
        FeaturevisorModuleApi api = setup();
        Map<String, Object> value = new HashMap<>(Map.of("accountType", "business", "password", "a", "confirm", "a"));
        MatchConditionsOptions readers = new MatchConditionsOptions()
            .reader("input", path -> value.containsKey(path) ? value.get(path) : ConditionReader.ABSENT);

        assertTrue(api.matchConditions(Map.of("and", List.of("dutch", leaf("accountType", "equals", "business"))), Map.of(), readers));
        Map<String, Object> same = new HashMap<>(Map.of("input", "confirm", "operator", "equals", "valueFrom", Map.of("input", "password")));
        assertTrue(api.matchConditions(same, Map.of(), readers));
        value.put("confirm", "b");
        assertFalse(api.matchConditions(same, Map.of(), readers));
        // `value` is always a value, even an object naming a reader.
        value.put("confirm", "a");
        assertFalse(api.matchConditions(leaf("confirm", "equals", Map.of("input", "password")), Map.of(), readers));
        // A pattern read from a value never runs, nor a source neither the SDK nor a reader knows.
        assertFalse(api.matchConditions(Map.of("input", "confirm", "operator", "matches", "valueFrom", Map.of("input", "password")), Map.of(), readers));
        assertFalse(api.matchConditions(Map.of("not", List.of(Map.of("input", "confirm", "operator", "equals", "valueFrom", Map.of("session", "country")))), Map.of(), readers));
        // An attribute is read from the context, as any comparison reads it.
        assertFalse(api.matchConditions(Map.of("input", "confirm", "operator", "equals", "valueFrom", Map.of("attribute", "country")), Map.of(), readers));
        assertTrue(api.matchConditions(Map.of("input", "confirm", "operator", "equals", "valueFrom", Map.of("attribute", "country")), Map.of("country", "a"), readers));
        // Without a reader for its kind, a leaf does not match.
        assertFalse(api.matchConditions(leaf("accountType", "equals", "business"), Map.of()));
        // Absent differs from null.
        assertTrue(api.matchConditions(Map.of("input", "missing", "operator", "notExists"), Map.of(), readers));
        assertFalse(api.matchConditions(Map.of("input", "missing", "operator", "isNull"), Map.of(), readers));
        // Without a value to compare, JavaScript compares with undefined, which only an absent read equals.
        value.put("nothing", null);
        assertTrue(api.matchConditions(Map.of("input", "missing", "operator", "equals"), Map.of(), readers));
        assertFalse(api.matchConditions(Map.of("input", "nothing", "operator", "equals"), Map.of(), readers));
        assertTrue(api.matchConditions(Map.of("input", "nothing", "operator", "notEquals"), Map.of(), readers));
        assertFalse(api.matchConditions(Map.of("input", "nothing", "operator", "equals", "valueFrom", Map.of("input", "missing")), Map.of(), readers));
    }

    @Test
    void featureLeavesReachModulesAsDependenciesOfThePackagesEntry() {
        List<String> seen = new ArrayList<>();
        FeaturevisorModule observer = new FeaturevisorModule("observer").afterEvaluation((evaluation, options) -> {
            DependencyOf parent = options.getDependencyOf();
            seen.add(evaluation.getFeatureKey() + " for " + parent.getType() + " " + parent.getKey());
            return evaluation;
        });
        FeaturevisorModuleApi api = setup(observer);
        assertTrue(api.matchConditions(List.of(Map.of("feature", "paid")), Map.of(),
            new MatchConditionsOptions().type("schema").key("signUp")));
        assertEquals(List.of("paid for schema signUp"), seen);
    }

    @Test
    void readRunsTheModulesForTheEntryAsAGetterDoesAndAnswersInOneSession() {
        List<String> before = new ArrayList<>();
        List<String> after = new ArrayList<>();
        FeaturevisorModule geo = new FeaturevisorModule("geo")
            .beforeEvaluation(options -> {
                if (options.getKey() != null) {
                    before.add(options.getType() + " " + options.getKey() + " " + options.getContext().get("country"));
                }
                // A module that adds context, as one reading a request's country would.
                Map<String, Object> context = new HashMap<>(options.getContext());
                context.put("country", "nl");
                return options.copy().context(context);
            })
            .afterEvaluation((evaluation, options) -> {
                DependencyOf parent = options.getDependencyOf();
                after.add(evaluation.getFeatureKey() + " for " + parent.getType() + " " + parent.getKey());
                return evaluation;
            });
        FeaturevisorModuleApi api = setup(geo);

        Map<String, Object> result = api.read(
            new PackageEvaluationRequest("schema", "signUp").context(Map.of("country", "de")),
            scope -> Map.of(
                "country", scope.getContext().get("country"),
                "dutch", scope.matchConditions("dutch"),
                "paid", scope.matchConditions(List.of(Map.of("feature", "paid"))),
                "payingDutch", scope.matchConditions("payingDutch")));

        assertEquals(Map.of("country", "nl", "dutch", true, "paid", true, "payingDutch", true), result);
        assertEquals(List.of("schema signUp de"), before);
        // The feature is read once in the evaluation's session, for the entry.
        assertEquals(List.of("paid for schema signUp"), after);
    }

    @Test
    void aConditionThatCannotBeAnsweredReportsEvaluationErrorAndDoesNotMatch() {
        FeaturevisorModuleApi api = setup();
        MatchConditionsOptions readers = new MatchConditionsOptions().reader("input", path -> {
            throw new IllegalStateException("broken reader");
        });
        assertFalse(api.matchConditions(leaf("x", "equals", 1), Map.of(), readers));
        assertEquals(List.of("evaluation_error"), diagnostics);
    }

    @Test
    void findUnsupportedConditionNamesAConstructTheSdkDoesNotKnow() {
        FeaturevisorModuleApi api = setup();
        Map<String, ConditionReader> readers = Map.of("input", path -> ConditionReader.ABSENT);
        List<Object> within = List.of(Map.of("attribute", "plan", "operator", "within", "value", List.of(1, 2)));
        Map<String, Object> ageLeaf = new java.util.LinkedHashMap<>();
        ageLeaf.put("input", "age");
        ageLeaf.put("operator", "equals");
        ageLeaf.put("value", 1);
        List<Object> age = List.of(ageLeaf);
        assertEquals("operator within", api.findUnsupportedCondition(within, Map.of()));
        assertEquals("comparison input,operator,value", api.findUnsupportedCondition(age, Map.of()));
        // The leaves its readers name are known, as matchConditions knows them.
        assertEquals(null, api.findUnsupportedCondition(age, readers));
        assertEquals("operator within", api.findUnsupportedCondition(
            "{\"and\":[\"dutch\",{\"attribute\":\"plan\",\"operator\":\"within\",\"value\":[]}]}", Map.of()));
        assertEquals(null, api.findUnsupportedCondition("dutch", Map.of()));
        assertEquals(null, api.findUnsupportedCondition("*", Map.of()));
        assertEquals(null, api.findUnsupportedCondition(List.of(Map.of("feature", "paid")), Map.of()));
        // Asking reports nothing.
        assertTrue(diagnostics.isEmpty());
    }
}

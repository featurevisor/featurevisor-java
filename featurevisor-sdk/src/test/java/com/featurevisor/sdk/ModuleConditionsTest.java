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
        // A pattern read from a value never runs, nor a source no reader answers.
        assertFalse(api.matchConditions(Map.of("input", "confirm", "operator", "matches", "valueFrom", Map.of("input", "password")), Map.of(), readers));
        assertFalse(api.matchConditions(Map.of("input", "confirm", "operator", "equals", "valueFrom", Map.of("attribute", "country")), Map.of(), readers));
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
    void aConditionThatCannotBeAnsweredReportsEvaluationErrorAndDoesNotMatch() {
        FeaturevisorModuleApi api = setup();
        MatchConditionsOptions readers = new MatchConditionsOptions().reader("input", path -> {
            throw new IllegalStateException("broken reader");
        });
        assertFalse(api.matchConditions(leaf("x", "equals", 1), Map.of(), readers));
        assertEquals(List.of("evaluation_error"), diagnostics);
    }
}

package com.featurevisor.sdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * Runs conformance/conditions-today.json: every operator compared with a literal, with the
 * attribute matching, not matching, of another type, missing and null. Comparisons with a
 * literal keep these answers, so each case runs through the typed {@link Condition} matcher, as
 * sdk-v3.json's conditionCases do, through the matcher a datafile's conditions reach as JSON,
 * and in a flag's rule.
 */
class ConditionsTodayConformanceTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private JsonNode fixture() throws Exception {
        try (InputStream stream = getClass().getResourceAsStream("/conformance/conditions-today.json")) {
            return JSON.readTree(stream);
        }
    }

    private static InstanceEvaluationDataProvider matcher() {
        DatafileContent datafile = new DatafileContent();
        datafile.setSchemaVersion("2");
        datafile.setRevision("conditions-today");
        datafile.setSegments(new HashMap<>());
        datafile.setFeatures(new HashMap<>());
        return new InstanceEvaluationDataProvider(new InstanceEvaluationDataProvider.InstanceEvaluationDataProviderOptions()
            .datafile(datafile)
            .diagnostics(DiagnosticReporter.createDiagnosticReporter(
                new DiagnosticReporter.DiagnosticReporterOptions().level(FeaturevisorLogLevel.FATAL))));
    }

    @Test
    void isTheVersionThisRunnerKnows() throws Exception {
        JsonNode fixture = fixture();
        assertEquals(1, fixture.get("version").asInt());
        assertTrue(fixture.get("cases").size() > 0);
    }

    @TestFactory
    @SuppressWarnings("unchecked")
    Stream<DynamicTest> cases() throws Exception {
        InstanceEvaluationDataProvider matcher = matcher();
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode testCase : fixture().get("cases")) {
            String name = testCase.get("name").asText();
            tests.add(DynamicTest.dynamicTest(name, () -> {
                boolean expected = testCase.get("expected").asBoolean();
                Map<String, Object> context = JSON.convertValue(testCase.get("context"), Map.class);
                Condition typed = JSON.treeToValue(testCase.get("condition"), Condition.class);
                assertEquals(expected, matcher.allConditionsAreMatched(typed, context), name + " (typed)");
                Object raw = JSON.convertValue(testCase.get("condition"), Object.class);
                assertEquals(expected, matcher.allConditionsAreMatched(raw, context), name + " (JSON)");
                assertEquals(expected, inARule(testCase.get("condition"), context), name + " (rule)");
            }));
        }
        return tests.stream();
    }

    /** Whether the condition matches as a flag's only rule, through a full evaluation. */
    private static boolean inARule(JsonNode condition, Map<String, Object> context) throws Exception {
        String datafile = "{\"schemaVersion\":\"4\",\"revision\":\"conditions-today\",\"segments\":{},"
            + "\"features\":{\"subject\":{\"bucketBy\":\"userId\",\"traffic\":[{\"key\":\"subject\","
            + "\"conditions\":" + JSON.writeValueAsString(condition) + ",\"percentage\":100000}]}}}";
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile)
            .logLevel(FeaturevisorLogLevel.FATAL));
        try {
            Map<String, Object> withUser = new HashMap<>(context);
            withUser.put("userId", "user-1");
            return f.isEnabled("subject", withUser);
        } finally {
            f.close();
        }
    }
}

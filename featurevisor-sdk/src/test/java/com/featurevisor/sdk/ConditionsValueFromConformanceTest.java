package com.featurevisor.sdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * Runs conformance/conditions-value-from.json: comparisons whose other side is read through
 * {@code valueFrom}, and conditions this SDK does not know failing closed. Each case evaluates
 * the flag or global variable {@code subject} twice, then compares the
 * {@code condition_unsupported} diagnostics by code, level and the details the case lists, so a
 * definition reports once however often it is read. A case in the {@code update} group then
 * applies each of its updates and does the same again. Any other warning or error fails the case,
 * since it would have failed for another reason, except an error in a case that expects one and
 * a warning whose code the case lists in {@code tolerated}, which may appear or not.
 */
class ConditionsValueFromConformanceTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private JsonNode fixture() throws Exception {
        try (InputStream stream = getClass().getResourceAsStream("/conformance/conditions-value-from.json")) {
            return JSON.readTree(stream);
        }
    }

    @Test
    void namesEveryCaseOnce() throws Exception {
        JsonNode fixture = fixture();
        assertEquals(3, fixture.get("version").asInt());
        Set<String> names = new HashSet<>();
        Set<String> groups = new HashSet<>();
        for (JsonNode testCase : fixture.get("cases")) {
            names.add(testCase.get("name").asText());
            groups.add(testCase.get("group").asText());
        }
        assertEquals(fixture.get("cases").size(), names.size());
        assertEquals(Set.of("unsupported", "attribute", "variable", "feature", "known", "update", "malformed"), groups);
    }

    @TestFactory
    Stream<DynamicTest> cases() throws Exception {
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode testCase : fixture().get("cases")) {
            String name = testCase.get("name").asText();
            tests.add(DynamicTest.dynamicTest(name, () -> run(name, testCase)));
        }
        return tests.stream();
    }

    /**
     * The case's two evaluations, then for each of its updates the datafile applied with
     * {@code setDatafile}, merged or replacing, and two more. Diagnostics go to the step running
     * now, so each update compares what it reported itself, its loading included.
     */
    @SuppressWarnings("unchecked")
    private static void run(String name, JsonNode testCase) throws Exception {
        AtomicReference<JsonNode> step = new AtomicReference<>(testCase);
        List<FeaturevisorDiagnostic> diagnostics = new ArrayList<>();
        List<String> others = new ArrayList<>();
        // Warnings an SDK may give or not, such as one about a malformed comparison.
        Set<String> tolerated = new HashSet<>();
        testCase.path("tolerated").forEach(code -> tolerated.add(code.asText()));
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(JSON.writeValueAsString(testCase.get("datafile")))
            .logLevel(FeaturevisorLogLevel.WARN)
            .onDiagnostic(diagnostic -> {
                boolean expectsError = "error".equals(step.get().get("expected").path("reason").asText(null));
                if (Supported.CODE.equals(diagnostic.getCode())) diagnostics.add(diagnostic);
                else if (diagnostic.getLevel() == FeaturevisorLogLevel.WARN && tolerated.contains(diagnostic.getCode())) return;
                // Anything else failed the case for another reason, unless it expects an error.
                else if (!(expectsError && diagnostic.getLevel() == FeaturevisorLogLevel.ERROR)) {
                    others.add(diagnostic.getLevel() + " " + diagnostic.getCode());
                }
            }));
        try {
            Map<String, Object> context = JSON.convertValue(testCase.get("context"), Map.class);
            boolean flag = "flag".equals(testCase.get("type").asText());
            check(name, f, flag, context, testCase, diagnostics);
            int index = 0;
            for (JsonNode update : testCase.path("updates")) {
                String label = name + ", update " + index++;
                step.set(update);
                diagnostics.clear();
                assertTrue(f.setDatafile(JSON.writeValueAsString(update.get("datafile")),
                    update.path("replace").asBoolean(false)), label + " loads");
                check(label, f, flag, context, update, diagnostics);
            }
            assertEquals(List.of(), others, name + ", other warnings and errors");
        } finally {
            f.close();
        }
    }

    /** Evaluates {@code subject} twice and compares the step's expected fields and diagnostics. */
    @SuppressWarnings("unchecked")
    private static void check(String name, Featurevisor f, boolean flag, Map<String, Object> context, JsonNode step,
            List<FeaturevisorDiagnostic> diagnostics) {
        Map<String, Object> expected = JSON.convertValue(step.get("expected"), Map.class);
        for (int attempt = 0; attempt < 2; attempt++) {
            Evaluation evaluation = flag
                ? f.evaluateFlag("subject", context)
                : f.evaluateVariable("subject", context);
            assertEquals(expected, observed(evaluation, expected.keySet()), name + ", attempt " + attempt);
        }
        JsonNode wanted = step.get("diagnostics");
        List<Map<String, Object>> actual = new ArrayList<>();
        for (FeaturevisorDiagnostic diagnostic : diagnostics) {
            Map<String, Object> details = new LinkedHashMap<>();
            if (wanted.size() > 0) {
                wanted.get(0).get("details").fieldNames().forEachRemaining(key ->
                    details.put(key, diagnostic.getDetails().get(key)));
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("code", diagnostic.getCode());
            entry.put("level", diagnostic.getLevel().name().toLowerCase(java.util.Locale.ROOT));
            entry.put("details", details);
            actual.add(entry);
        }
        assertEquals(JSON.convertValue(wanted, List.class), actual, name + ", diagnostics");
    }

    /** The fields of an evaluation a case names, as JavaScript names them. */
    private static Map<String, Object> observed(Evaluation evaluation, Set<String> keys) {
        Map<String, Object> observed = new LinkedHashMap<>();
        for (String key : keys) {
            switch (key) {
                case "enabled": observed.put(key, evaluation.getEnabled()); break;
                case "ruleKey": observed.put(key, evaluation.getRuleKey()); break;
                case "reason": observed.put(key, evaluation.getReason()); break;
                case "variableValue": observed.put(key, evaluation.getVariableValue()); break;
                case "variableOverrideKey": observed.put(key, evaluation.getVariableOverrideKey()); break;
                default: throw new IllegalStateException("No reader for the evaluation field " + key);
            }
        }
        return observed;
    }
}

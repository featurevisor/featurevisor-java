package com.featurevisor.sdk;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * Runs conformance/conditions-value-from.json: comparisons whose other side is read through
 * {@code valueFrom}, and conditions this SDK does not know failing closed. Each case evaluates
 * the flag or global variable {@code subject} twice, then compares the
 * {@code condition_unsupported} diagnostics by code, level and the details the case lists, so a
 * definition reports once however often it is read. Any other warning or error fails the case,
 * since it would have failed for another reason, except an error in a case that expects one.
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
        assertEquals(1, fixture.get("version").asInt());
        Set<String> names = new HashSet<>();
        Set<String> groups = new HashSet<>();
        for (JsonNode testCase : fixture.get("cases")) {
            names.add(testCase.get("name").asText());
            groups.add(testCase.get("group").asText());
        }
        assertEquals(fixture.get("cases").size(), names.size());
        assertEquals(Set.of("unsupported", "attribute", "variable", "feature", "known"), groups);
    }

    @TestFactory
    @SuppressWarnings("unchecked")
    Stream<DynamicTest> cases() throws Exception {
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode testCase : fixture().get("cases")) {
            String name = testCase.get("name").asText();
            tests.add(DynamicTest.dynamicTest(name, () -> {
                List<FeaturevisorDiagnostic> diagnostics = new ArrayList<>();
                List<String> others = new ArrayList<>();
                boolean expectsError = "error".equals(testCase.get("expected").path("reason").asText(null));
                Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
                    .datafileString(JSON.writeValueAsString(testCase.get("datafile")))
                    .logLevel(FeaturevisorLogLevel.WARN)
                    .onDiagnostic(diagnostic -> {
                        if (Supported.CODE.equals(diagnostic.getCode())) diagnostics.add(diagnostic);
                        // Anything else failed the case for another reason, unless it expects an error.
                        else if (!(expectsError && diagnostic.getLevel() == FeaturevisorLogLevel.ERROR)) {
                            others.add(diagnostic.getLevel() + " " + diagnostic.getCode());
                        }
                    }));
                try {
                    Map<String, Object> context = JSON.convertValue(testCase.get("context"), Map.class);
                    Map<String, Object> expected = JSON.convertValue(testCase.get("expected"), Map.class);
                    for (int attempt = 0; attempt < 2; attempt++) {
                        Evaluation evaluation = "flag".equals(testCase.get("type").asText())
                            ? f.evaluateFlag("subject", context)
                            : f.evaluateVariable("subject", context);
                        assertEquals(expected, observed(evaluation, expected.keySet()), name + ", attempt " + attempt);
                    }
                    JsonNode wanted = testCase.get("diagnostics");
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
                    assertEquals(List.of(), others, name + ", other warnings and errors");
                } finally {
                    f.close();
                }
            }));
        }
        return tests.stream();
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

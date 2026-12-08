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
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/** Runs conformance/sdk-package-conditions.json: conditions in a package evaluation, as packages answer them. */
class PackageConditionsConformanceTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private JsonNode fixture() throws Exception {
        try (InputStream stream = getClass().getResourceAsStream("/conformance/sdk-package-conditions.json")) {
            return JSON.readTree(stream);
        }
    }

    @Test
    void isTheVersionThisRunnerKnows() throws Exception {
        JsonNode fixture = fixture();
        assertEquals("featurevisor.sdk-package-conditions", fixture.get("kind").asText());
        assertEquals(1, fixture.get("schemaVersion").asInt());
        assertTrue(fixture.get("cases").size() > 0);
    }

    @TestFactory
    @SuppressWarnings("unchecked")
    Stream<DynamicTest> cases() throws Exception {
        JsonNode fixture = fixture();
        String datafile = JSON.writeValueAsString(fixture.get("datafile"));
        Map<String, Object> instanceContext = JSON.convertValue(fixture.get("context"), Map.class);
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode testCase : fixture.get("cases")) {
            String name = testCase.get("name").asText();
            JsonNode written = testCase.get("conditions");
            // As written, and as JSON text, which Core writes. Conditions already written as
            // text, or a segment key, are passed as they are.
            Object asWritten = JSON.convertValue(written, Object.class);
            Object asText = written.isTextual() ? written.asText() : JSON.writeValueAsString(written);
            tests.add(run(name + ", as written", testCase, asWritten, datafile, instanceContext));
            tests.add(run(name + ", as text", testCase, asText, datafile, instanceContext));
        }
        return tests.stream();
    }

    @SuppressWarnings("unchecked")
    private static DynamicTest run(String name, JsonNode testCase, Object conditions, String datafile,
            Map<String, Object> instanceContext) {
        return DynamicTest.dynamicTest(name, () -> {
            // Any warning or error other than an unknown construct failed the case for another reason.
            List<String> others = new ArrayList<>();
            Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
                .datafileString(datafile)
                .context(instanceContext)
                .logLevel(FeaturevisorLogLevel.WARN)
                .onDiagnostic(diagnostic -> {
                    if (!Supported.CODE.equals(diagnostic.getCode())) {
                        others.add(diagnostic.getLevel() + " " + diagnostic.getCode());
                    }
                }));
            try {
                if (testCase.has("module")) {
                    // A module whose beforeEvaluation merges this context over every evaluation's.
                    Map<String, Object> added = JSON.convertValue(testCase.get("module").get("context"), Map.class);
                    f.addModule(new FeaturevisorModule("context").beforeEvaluation(options -> {
                        Map<String, Object> merged = new HashMap<>(options.getContext());
                        merged.putAll(added);
                        return options.copy().context(merged);
                    }));
                }
                AtomicReference<FeaturevisorModuleApi> api = new AtomicReference<>();
                f.addModule(new FeaturevisorModule("package").setup(api::set));
                Map<String, Object> context = testCase.has("context")
                    ? JSON.convertValue(testCase.get("context"), Map.class)
                    : Map.of();
                boolean expected = testCase.get("expected").asBoolean();
                Map<String, ConditionReader> readers = new HashMap<>();
                if (testCase.has("input")) {
                    Map<String, Object> input = JSON.convertValue(testCase.get("input"), Map.class);
                    // An absent key reads as nothing, which differs from null.
                    readers.put("input", path -> input.containsKey(path) ? input.get(path) : ConditionReader.ABSENT);
                }
                // Twice, so a cached answer is the answer, each in a package evaluation as a package makes one.
                for (int attempt = 0; attempt < 2; attempt++) {
                    boolean matched = api.get().evaluate(
                        new PackageEvaluationRequest("schema", "subject").context(context),
                        scope -> scope.matchConditions(conditions, readers));
                    assertEquals(expected, matched, name + ", attempt " + attempt);
                }
                assertEquals(List.of(), others, name + ", other warnings and errors");
            } finally {
                f.close();
            }
        });
    }
}

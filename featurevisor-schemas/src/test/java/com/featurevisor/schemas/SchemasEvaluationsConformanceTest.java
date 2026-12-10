package com.featurevisor.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.featurevisor.sdk.Evaluation;
import com.featurevisor.sdk.Featurevisor;
import com.featurevisor.sdk.FeaturevisorLogLevel;
import com.featurevisor.sdk.FeaturevisorModule;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * Runs conformance/schemas-evaluations.json: what a schema validation tells observers, and the
 * result built from what {@code afterEvaluation} returns.
 */
class SchemasEvaluationsConformanceTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static JsonNode fixture() throws Exception {
        try (InputStream stream = SchemasEvaluationsConformanceTest.class.getResourceAsStream("/conformance/schemas-evaluations.json")) {
            return JSON.readTree(stream);
        }
    }

    /** Refuses a fixture of another kind or version before any case runs. */
    private static JsonNode known(JsonNode fixture) {
        assertEquals("featurevisor.schemas-evaluations", fixture.get("kind").asText(), "fixture kind");
        assertEquals(1, fixture.get("schemaVersion").asInt(), "fixture version");
        return fixture;
    }

    @Test
    void isTheVersionThisRunnerKnows() throws Exception {
        assertTrue(known(fixture()).get("cases").size() > 0);
    }

    @TestFactory
    Stream<DynamicTest> cases() throws Exception {
        JsonNode fixture = known(fixture());
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode testCase : fixture.get("cases")) {
            tests.add(DynamicTest.dynamicTest(testCase.get("name").asText(), () -> run(fixture, testCase)));
        }
        return tests.stream();
    }

    @SuppressWarnings("unchecked")
    private static void run(JsonNode fixture, JsonNode testCase) throws Exception {
        String name = testCase.get("name").asText();
        // Every module the case describes is read before any is added.
        List<FeaturevisorModule> modules = new ArrayList<>();
        int index = 0;
        for (JsonNode spec : testCase.path("modules")) modules.add(moduleOf(spec, index++));

        List<Map<String, Object>> observations = new ArrayList<>();
        List<String> diagnostics = Collections.synchronizedList(new ArrayList<>());
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(JSON.writeValueAsString(fixture.get("datafile")))
            .context(JSON.convertValue(fixture.get("context"), Map.class))
            .logLevel(FeaturevisorLogLevel.WARN)
            .onDiagnostic(diagnostic -> diagnostics.add(diagnostic.getCode())));
        try {
            for (FeaturevisorModule module : modules) assertTrue(f.addModule(module) != null, name);
            assertTrue(f.addModule(new FeaturevisorModule("recorder").observeEvaluation((evaluation, options) -> {
                Map<String, Object> observation = new LinkedHashMap<>();
                observation.put("type", evaluation.getType());
                observation.put("key", evaluation.getKey());
                observation.put("source", options.getSource());
                observation.put("reason", evaluation.getReason());
                Object value = Evaluation.TYPE_FLAG.equals(evaluation.getType()) ? evaluation.getEnabled() : evaluation.getDetails();
                if (value != null) observation.put("value", value);
                observations.add(observation);
            })) != null, name);
            Schemas s = Schemas.create(f);
            ValidationResult result = s.get(testCase.get("schema").asText()).validate(JSON.convertValue(testCase.get("value"), Object.class));

            List<Map<String, Object>> expectedIssues = JSON.convertValue(testCase.get("issues"), List.class);
            List<Map<String, Object>> actualIssues = new ArrayList<>();
            for (SchemaIssue issue : result.getIssues()) {
                Map<String, Object> portable = new LinkedHashMap<>();
                portable.put("path", issue.getPath());
                portable.put("code", issue.getCode());
                if (issue.getMutation() != null) portable.put("mutation", issue.getMutation());
                actualIssues.add(portable);
            }
            assertEquals(issuesOf(expectedIssues), issuesOf(actualIssues, expectedIssues), name + ", issues");

            List<Map<String, Object>> expectedObservations = JSON.convertValue(testCase.get("observations"), List.class);
            assertEquals(observed(expectedObservations), observed(JSON.convertValue(JSON.valueToTree(observations), List.class)),
                name + ", observations");

            // A case without diagnostics expects none.
            List<String> expectedDiagnostics = new ArrayList<>();
            for (JsonNode code : testCase.path("diagnostics")) expectedDiagnostics.add(code.asText());
            List<String> actualDiagnostics = new ArrayList<>(diagnostics);
            Collections.sort(expectedDiagnostics);
            Collections.sort(actualDiagnostics);
            assertEquals(expectedDiagnostics, actualDiagnostics, name + ", diagnostics");
        } finally {
            f.close();
        }
    }

    /** Expected issues by path and code, and mutation where one gives it, as canonical JSON in a stable order. */
    private static List<String> issuesOf(List<Map<String, Object>> issues) {
        List<String> portable = new ArrayList<>();
        for (Map<String, Object> issue : issues) portable.add(portable(issue, issue.get("mutation") != null));
        Collections.sort(portable);
        return portable;
    }

    /**
     * Actual issues written as the expected issue each answers writes it, so an issue's mutation
     * is compared only where the expected issue gives one. Each expected issue takes one actual
     * issue of its path and code, those naming a mutation first, and the issues left over are
     * written with their mutations, so they fail the comparison.
     */
    private static List<String> issuesOf(List<Map<String, Object>> actual, List<Map<String, Object>> expected) {
        List<Map<String, Object>> left = new ArrayList<>(actual);
        List<Map<String, Object>> ordered = new ArrayList<>(expected);
        ordered.sort((a, b) -> Boolean.compare(b.get("mutation") != null, a.get("mutation") != null));
        List<String> portable = new ArrayList<>();
        for (Map<String, Object> wanted : ordered) {
            boolean named = wanted.get("mutation") != null;
            for (Iterator<Map<String, Object>> candidates = left.iterator(); candidates.hasNext();) {
                Map<String, Object> issue = candidates.next();
                if (portable(issue, named).equals(portable(wanted, named))) {
                    portable.add(portable(issue, named));
                    candidates.remove();
                    break;
                }
            }
        }
        for (Map<String, Object> issue : left) portable.add(portable(issue, true));
        Collections.sort(portable);
        return portable;
    }

    private static String portable(Map<String, Object> issue, boolean withMutation) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("path", issue.get("path"));
        fields.put("code", issue.get("code"));
        if (withMutation && issue.get("mutation") != null) fields.put("mutation", issue.get("mutation"));
        return Json.stringify(canonical(fields));
    }

    /**
     * Observations as canonical JSON, in order, with a schema's issues in a stable order, and a
     * missing hash and a null one alike.
     */
    @SuppressWarnings("unchecked")
    private static List<String> observed(List<Map<String, Object>> observations) {
        List<String> written = new ArrayList<>();
        for (Map<String, Object> observation : observations) {
            Map<String, Object> copy = new LinkedHashMap<>(observation);
            if ("schema".equals(copy.get("type")) && copy.get("value") instanceof Map) {
                Map<String, Object> details = new LinkedHashMap<>((Map<String, Object>) copy.get("value"));
                if (details.get("hash") == null) details.remove("hash");
                List<Map<String, Object>> issues = (List<Map<String, Object>>) details.get("issues");
                if (issues != null) details.put("issues", issuesOf(issues));
                copy.put("value", details);
            }
            written.add(Json.stringify(canonical(copy)));
        }
        return written;
    }

    private static final java.util.Set<String> SETTABLE = java.util.Set.of("reason");

    /** An {@code afterEvaluation} that returns, for an evaluation of its type, a copy with the fields in {@code set}. */
    private static FeaturevisorModule moduleOf(JsonNode spec, int index) {
        for (Iterator<String> parts = spec.fieldNames(); parts.hasNext();) {
            String part = parts.next();
            if (!part.equals("afterEvaluation")) throw new IllegalArgumentException("Unknown module part " + part);
        }
        JsonNode after = spec.get("afterEvaluation");
        for (Iterator<String> parts = after.fieldNames(); parts.hasNext();) {
            String part = parts.next();
            if (!part.equals("type") && !part.equals("set")) throw new IllegalArgumentException("Unknown afterEvaluation part " + part);
        }
        String type = after.get("type").asText();
        Map<String, String> set = new LinkedHashMap<>();
        for (Iterator<Map.Entry<String, JsonNode>> fields = after.get("set").fields(); fields.hasNext();) {
            Map.Entry<String, JsonNode> field = fields.next();
            if (!SETTABLE.contains(field.getKey())) throw new IllegalArgumentException("Cannot set " + field.getKey());
            set.put(field.getKey(), field.getValue().asText());
        }
        return new FeaturevisorModule("case-module-" + index).afterEvaluation((evaluation, options) -> {
            if (!type.equals(evaluation.getType())) return evaluation;
            Evaluation changed = evaluation.copy();
            changed.setReason(set.get("reason"));
            return changed;
        });
    }

    private static Object canonical(Object value) {
        if (value instanceof Map) {
            Map<String, Object> sorted = new TreeMap<>();
            ((Map<?, ?>) value).forEach((key, item) -> sorted.put(String.valueOf(key), canonical(item)));
            return sorted;
        }
        if (value instanceof List) {
            List<Object> list = new ArrayList<>();
            for (Object item : (List<?>) value) list.add(canonical(item));
            return list;
        }
        return value;
    }
}

package com.featurevisor.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.featurevisor.sdk.Featurevisor;
import com.featurevisor.sdk.FeaturevisorLogLevel;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/** Runs conformance/schemas-validation.json, the cases every schemas package passes. */
class SchemasConformanceTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static JsonNode fixture() throws Exception {
        try (InputStream stream = SchemasConformanceTest.class.getResourceAsStream("/conformance/schemas-validation.json")) {
            return JSON.readTree(stream);
        }
    }

    @Test
    void isTheVersionThisRunnerKnows() throws Exception {
        JsonNode fixture = fixture();
        assertEquals("featurevisor.schemas-validation", fixture.get("kind").asText());
        assertEquals(3, fixture.get("schemaVersion").asInt());
        assertTrue(fixture.get("cases").size() > 0);
    }

    @TestFactory
    Stream<DynamicTest> cases() throws Exception {
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode testCase : fixture().get("cases")) {
            tests.add(DynamicTest.dynamicTest(testCase.get("name").asText(), () -> run(testCase)));
        }
        return tests.stream();
    }

    @SuppressWarnings("unchecked")
    private static void run(JsonNode testCase) throws Exception {
        ObjectNode datafile = JSON.createObjectNode();
        datafile.put("schemaVersion", "4");
        datafile.put("revision", "1");
        datafile.set("segments", testCase.has("segments") ? testCase.get("segments") : JSON.createObjectNode());
        datafile.set("features", JSON.createObjectNode());
        datafile.set("variables", testCase.has("variables") ? testCase.get("variables") : JSON.createObjectNode());
        datafile.set("schemas", testCase.get("schemas"));
        Map<String, Object> context = testCase.has("context") ? JSON.convertValue(testCase.get("context"), Map.class) : Map.of();
        List<String> diagnostics = Collections.synchronizedList(new ArrayList<>());
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(JSON.writeValueAsString(datafile))
            .context(context)
            // Errors reach onDiagnostic only at their own level or below.
            .logLevel(FeaturevisorLogLevel.ERROR)
            .onDiagnostic(diagnostic -> diagnostics.add(diagnostic.getCode())));
        Schemas schemas = Schemas.create(f);
        Object value = JSON.convertValue(testCase.get("value"), Object.class);

        List<String> expected = new ArrayList<>();
        for (JsonNode issue : testCase.get("issues")) expected.add(portable(JSON.convertValue(issue, Map.class)));
        Collections.sort(expected);

        // Twice, so a compiled schema answers as a fresh one does.
        for (int run = 0; run < 2; run++) {
            ValidationResult result = schemas.validate(testCase.get("schema").asText(), value);
            List<String> actual = new ArrayList<>();
            for (SchemaIssue issue : result.getIssues()) {
                Map<String, Object> portable = new LinkedHashMap<>();
                portable.put("code", issue.getCode());
                portable.put("path", issue.getPath());
                portable.put("params", issue.getParams());
                if (issue.getMutation() != null) portable.put("mutation", issue.getMutation());
                actual.add(portable(portable));
            }
            Collections.sort(actual);
            assertEquals(expected, actual, testCase.get("name").asText());
            // A value that passes answers with what the rules read, from validating and from parsing alike.
            if (result.isValid()) {
                String wanted = canonicalText(validated(testCase, value));
                assertEquals(wanted, canonicalText(result.getValue()), testCase.get("name").asText() + ", value");
                assertEquals(wanted, canonicalText(schemas.parse(testCase.get("schema").asText(), value)),
                    testCase.get("name").asText() + ", parsed");
            }
        }
        if (testCase.has("payload")) {
            assertEquals(canonicalText(JSON.convertValue(testCase.get("payload"), Object.class)),
                canonicalText(schemas.get(testCase.get("schema").asText()).withInput(value).getPayload()),
                testCase.get("name").asText() + ", payload");
        }
        // The error diagnostics the case reports, each once, when it gives them.
        if (testCase.has("diagnostics")) {
            List<String> expectedDiagnostics = new ArrayList<>();
            for (JsonNode code : testCase.get("diagnostics")) expectedDiagnostics.add(code.asText());
            Collections.sort(expectedDiagnostics);
            List<String> actualDiagnostics = new ArrayList<>(diagnostics);
            Collections.sort(actualDiagnostics);
            assertEquals(expectedDiagnostics, actualDiagnostics, testCase.get("name").asText());
        }
    }

    /** What a case that passes answers with: the value itself, unless the case says how it is read. */
    private static Object validated(JsonNode testCase, Object value) {
        for (String field : List.of("validated", "payload")) {
            if (testCase.has(field)) return JSON.convertValue(testCase.get(field), Object.class);
        }
        return value;
    }

    private static String canonicalText(Object value) {
        return Json.stringify(canonical(value));
    }

    /** An issue's portable fields as canonical JSON text: keys sorted, numbers as JavaScript writes them. */
    private static String portable(Map<String, Object> issue) {
        Map<String, Object> fields = new LinkedHashMap<>();
        for (String field : List.of("code", "path", "params", "mutation")) if (issue.containsKey(field)) fields.put(field, issue.get(field));
        return Json.stringify(canonical(fields));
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

package com.featurevisor.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.featurevisor.sdk.Featurevisor;
import com.featurevisor.sdk.FeaturevisorLogLevel;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * conformance/schemas-agreement.json: random schemas and values with what the JavaScript package answers
 * for each. A longer file, made by the monorepo's generator, is read from the path in
 * {@code FEATUREVISOR_SCHEMAS_AGREEMENT}.
 */
class SchemasAgreementTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static JsonNode fixture() throws Exception {
        String path = System.getenv("FEATUREVISOR_SCHEMAS_AGREEMENT");
        if (path != null && !path.isEmpty()) return JSON.readTree(new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8));
        try (InputStream stream = SchemasAgreementTest.class.getResourceAsStream("/conformance/schemas-agreement.json")) {
            return JSON.readTree(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void isTheVersionThisRunnerKnows() throws Exception {
        JsonNode fixture = fixture();
        assertEquals("featurevisor.schemas-agreement", fixture.get("kind").asText());
        assertEquals(2, fixture.get("schemaVersion").asInt());
        assertTrue(fixture.get("cases").size() > 0);
    }

    @TestFactory
    Stream<DynamicTest> cases() throws Exception {
        List<DynamicTest> tests = new ArrayList<>();
        int index = 0;
        JsonNode fixture = fixture();
        for (JsonNode testCase : fixture.get("cases")) {
            int at = index++;
            String about = testCase.path("about").asText();
            tests.add(DynamicTest.dynamicTest("case " + at + (about.isEmpty() ? "" : ", " + about), () -> run(fixture, testCase)));
        }
        return tests.stream();
    }

    private static List<Object> found(List<SchemaIssue> issues) {
        List<Object> found = new ArrayList<>();
        for (SchemaIssue issue : issues) {
            Map<String, Object> plain = new LinkedHashMap<>();
            plain.put("code", issue.getCode());
            plain.put("path", issue.getPath());
            plain.put("params", issue.getParams());
            if (issue.getMutation() != null) plain.put("mutation", issue.getMutation());
            plain.put("message", issue.getMessage());
            found.add(plain);
        }
        return found;
    }

    private static List<?> list(JsonNode node) {
        return node == null ? new ArrayList<>() : JSON.convertValue(node, List.class);
    }

    /** What the fixture leaves out of a field is what is empty. */
    private static String told(JsonNode node, String empty) {
        return node == null ? empty : Members.canonical(node);
    }

    private static Map<String, Object> flat(List<?> formErrors, Map<?, ?> fieldErrors) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fieldErrors.forEach((field, messages) -> fields.put((String) field, Members.unordered((List<?>) messages)));
        Map<String, Object> flat = new LinkedHashMap<>();
        flat.put("formErrors", Members.unordered(formErrors));
        flat.put("fieldErrors", fields);
        return flat;
    }

    /** The places of ordered issues, each once. */
    private static List<Object> places(List<SchemaIssue> issues) {
        List<Object> places = new ArrayList<>();
        for (SchemaIssue issue : issues) {
            if (places.isEmpty() || !places.get(places.size() - 1).equals(issue.getPath())) places.add(issue.getPath());
        }
        return places;
    }

    private static Object plain(JsonNode node) {
        return JSON.convertValue(node, Object.class);
    }

    private static Object valueAt(Object value, String path) {
        Object held = value;
        for (String step : path.split("\\.")) {
            if (held instanceof List) held = ((List<?>) held).get(Integer.parseInt(step));
            else if (held instanceof Map && ((Map<?, ?>) held).containsKey(step)) held = ((Map<?, ?>) held).get(step);
            else return SchemaHandle.ABSENT;
        }
        return held;
    }

    private static void run(JsonNode fixture, JsonNode testCase) throws Exception {
        ObjectNode datafile = JSON.createObjectNode();
        datafile.put("schemaVersion", "4");
        datafile.put("revision", "1");
        datafile.set("segments", fixture.get("segments"));
        datafile.set("variables", fixture.get("variables"));
        datafile.set("features", JSON.createObjectNode());
        datafile.set("schemas", testCase.get("schemas"));
        @SuppressWarnings("unchecked")
        Map<String, Object> context = JSON.convertValue(testCase.get("context"), Map.class);
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(JSON.writeValueAsString(datafile))
            .context(context)
            .logLevel(FeaturevisorLogLevel.FATAL));
        SchemaHandle handle = Schemas.create(f).get("form");
        assertEquals(Members.unordered(list(testCase.get("reads"))), Members.unordered(handle.getReads()), "reads");
        for (JsonNode answer : testCase.get("values")) {
            Object value = plain(answer.get("value"));
            String name = answer.get("value") + " in " + testCase.get("schemas") + " with " + testCase.get("context");
            SchemaResult result = handle.validate(value);
            // What was given never changes, and every issue names the schema validated.
            assertEquals(Members.canonical(answer.get("value")), Members.canonical(value), name + " given value");
            for (SchemaIssue issue : result.getIssues()) assertEquals("form", issue.getSchema(), name + " schema");
            assertEquals(Members.unordered(list(answer.get("issues"))), Members.unordered(found(result.getIssues())), name + " issues");
            SchemaHandle view = handle.withInput(value);
            if (result.isValid()) {
                assertEquals(Members.canonical(answer.get("validated")), Members.canonical(result.getValue()), name + " validated");
            } else {
                FlattenedIssues flattened = Schemas.flattenIssues(result.getIssues());
                JsonNode wanted = answer.get("flat");
                assertEquals(
                    Members.canonical(flat(list(wanted.get("formErrors")), JSON.convertValue(wanted.get("fieldErrors"), Map.class))),
                    Members.canonical(flat(flattened.getFormErrors(), flattened.getFieldErrors())), name + " flat");
                assertEquals(Members.canonical(answer.get("ordered")),
                    Members.canonical(places(Schemas.orderIssues(result.getIssues(), view))), name + " ordered");
            }
            assertEquals(Members.canonical(answer.get("payload")), Members.canonical(view.getPayload()), name + " payload");
            assertEquals(Members.canonical(answer.get("progress")), Members.canonical(Members.progress(view.getProgress())), name + " progress");
            assertEquals(Members.canonical(answer.get("startingValues")), Members.canonical(handle.startingValues(value)),
                name + " startingValues");
            assertEquals(Members.canonical(answer.get("posted")), Members.canonical(handle.fromFormData(list(answer.get("post")))),
                name + " posted");
            answer.get("fields").fields().forEachRemaining(entry -> {
                SchemaHandle field = view.field(entry.getKey());
                JsonNode each = entry.getValue();
                String at = name + " at " + entry.getKey();
                assertEquals(told(each.get("annotations"), "{}"), Members.canonical(field.getAnnotations()), at + " annotations");
                assertEquals(told(each.get("constraints"), "{}"), Members.canonical(Members.constraintsOf(field)), at + " constraints");
                assertEquals(told(each.get("options"), "[]"), Members.canonical(Members.optionsOf(field)), at + " options");
                assertEquals(each.has("renderAs") ? each.get("renderAs").asText() : null,
                    field.getRenderAs() == null ? null : field.getRenderAs().getValue(), at + " renderAs");
                assertEquals(each.has("excluded"), field.isExcluded(), at + " excluded");
                assertEquals(Members.unordered(list(each.get("issues"))), Members.unordered(found(field.validate(valueAt(value, entry.getKey())).getIssues())),
                    at + " issues");
                assertEquals(Members.unordered(list(each.get("dependents"))), Members.unordered(handle.getDependents(entry.getKey())),
                    at + " dependents");
            });
        }
    }
}

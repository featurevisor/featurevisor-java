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
        assertEquals(1, fixture.get("schemaVersion").asInt());
        assertTrue(fixture.get("cases").size() > 0);
    }

    @TestFactory
    Stream<DynamicTest> cases() throws Exception {
        List<DynamicTest> tests = new ArrayList<>();
        int index = 0;
        for (JsonNode testCase : fixture().get("cases")) {
            int at = index++;
            tests.add(DynamicTest.dynamicTest("case " + at, () -> run(testCase)));
        }
        return tests.stream();
    }

    private static String issueText(Map<String, Object> issue) {
        return Members.canonical(issue);
    }

    private static void run(JsonNode testCase) throws Exception {
        ObjectNode datafile = JSON.createObjectNode();
        datafile.put("schemaVersion", "4");
        datafile.put("revision", "1");
        datafile.set("segments", JSON.createObjectNode());
        datafile.set("features", JSON.createObjectNode());
        datafile.set("schemas", testCase.get("schemas"));
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(JSON.writeValueAsString(datafile))
            .logLevel(FeaturevisorLogLevel.FATAL));
        Schemas schemas = Schemas.create(f);
        SchemaHandle handle = schemas.get("form");
        assertEquals(Members.canonical(testCase.get("reads")), Members.canonical(handle.getReads()), "reads");
        for (JsonNode answer : testCase.get("values")) {
            Object value = JSON.convertValue(answer.get("value"), Object.class);
            String name = answer.get("value").toString();
            Object given = JSON.convertValue(answer.get("value"), Object.class);
            ValidationResult result = handle.validate(value);
            // What was given never changes, and every issue names the schema validated.
            assertEquals(Members.canonical(given), Members.canonical(value), name + " given value");
            for (SchemaIssue issue : result.getIssues()) assertEquals("form", issue.getSchema(), name + " schema");
            List<Object> found = new ArrayList<>();
            for (SchemaIssue issue : result.getIssues()) {
                Map<String, Object> plain = new LinkedHashMap<>();
                plain.put("code", issue.getCode());
                plain.put("path", issue.getPath());
                plain.put("params", issue.getParams());
                if (issue.getMutation() != null) plain.put("mutation", issue.getMutation());
                plain.put("message", issue.getMessage());
                found.add(plain);
            }
            List<Object> wanted = JSON.convertValue(answer.get("issues"), List.class);
            assertEquals(Members.unordered(wanted), Members.unordered(found), name + " issues");
            if (result.isValid()) {
                assertEquals(Members.canonical(answer.get("validated")), Members.canonical(result.getValue()), name + " validated");
            }
            SchemaHandle view = handle.withInput(value);
            assertEquals(Members.canonical(answer.get("payload")), Members.canonical(view.getPayload()), name + " payload");
            assertEquals(Members.canonical(answer.get("progress")), Members.canonical(Members.progress(view.getProgress())), name + " progress");
            assertEquals(Members.canonical(answer.get("startingValues")), Members.canonical(handle.startingValues(value)),
                name + " startingValues");
            answer.get("fields").fields().forEachRemaining(entry -> {
                SchemaHandle field = view.field(entry.getKey());
                JsonNode each = entry.getValue();
                String at = name + " at " + entry.getKey();
                assertEquals(Members.canonical(each.get("constraints")), Members.canonical(Members.constraintsOf(field)), at + " constraints");
                assertEquals(Members.canonical(each.get("options")), Members.canonical(Members.optionsOf(field)), at + " options");
                assertEquals(each.get("renderAs").isNull() ? null : each.get("renderAs").asText(),
                    field.getRenderAs() == null ? null : field.getRenderAs().getValue(), at + " renderAs");
                assertEquals(each.get("excluded").asBoolean(), field.isExcluded(), at + " excluded");
                assertEquals(Members.unordered(JSON.convertValue(each.get("dependents"), List.class)),
                    Members.unordered(handle.getDependents(entry.getKey())), at + " dependents");
            });
        }
    }
}

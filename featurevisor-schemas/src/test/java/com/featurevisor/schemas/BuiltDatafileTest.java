package com.featurevisor.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.featurevisor.sdk.Featurevisor;
import com.featurevisor.sdk.FeaturevisorLogLevel;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * conformance/schemas-datafile.json: a datafile the CLI built, with conditions
 * as JSON text, against what the JavaScript package answers for it, messages
 * and handle members included.
 */
class BuiltDatafileTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static JsonNode fixture() throws Exception {
        try (InputStream stream = BuiltDatafileTest.class.getResourceAsStream("/conformance/schemas-datafile.json")) {
            return JSON.readTree(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static Featurevisor instance(Map<String, Object> context) throws Exception {
        return Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(JSON.writeValueAsString(fixture().get("datafile")))
            .context(context)
            .logLevel(FeaturevisorLogLevel.FATAL));
    }

    @Test
    void isTheVersionThisRunnerKnows() throws Exception {
        JsonNode fixture = fixture();
        assertEquals("featurevisor.schemas-datafile", fixture.get("kind").asText());
        assertEquals(1, fixture.get("schemaVersion").asInt());
    }

    @Test
    @SuppressWarnings("unchecked")
    void validatesAsJavaScriptDoes() throws Exception {
        JsonNode expected = fixture();
        for (JsonNode testCase : expected.get("cases")) {
            Map<String, Object> context = JSON.convertValue(testCase.get("context"), Map.class);
            Schemas schemas = Schemas.create(instance(context));
            String schema = testCase.get("schema").asText();
            ValidationResult result = schemas.validate(schema, JSON.convertValue(testCase.get("value"), Object.class));
            List<Object> actual = new ArrayList<>();
            for (SchemaIssue issue : result.getIssues()) {
                Map<String, Object> plain = new LinkedHashMap<>();
                plain.put("message", issue.getMessage());
                plain.put("path", issue.getPath());
                plain.put("code", issue.getCode());
                plain.put("params", issue.getParams());
                plain.put("schema", issue.getSchema());
                if (issue.getMutation() != null) plain.put("mutation", issue.getMutation());
                actual.add(plain);
            }
            assertEquals(canonical(testCase.get("issues")), canonical(actual), schema + " " + testCase.get("value") + " " + context);
        }
    }

    @Test
    void describesFieldsAsJavaScriptDoes() throws Exception {
        JsonNode expected = fixture().get("members");
        Schemas schemas = Schemas.create(instance(Map.of()));
        SchemaHandle signUp = schemas.get("signUp");
        SchemaHandle business = signUp.withInput(Map.of("accountType", "business"));
        Map<String, SchemaHandle> handles = new LinkedHashMap<>();
        handles.put("signUp", signUp);
        handles.put("accountType", signUp.field("accountType"));
        handles.put("displayName", signUp.field("displayName"));
        handles.put("taxId", signUp.field("taxId"));
        handles.put("businessTaxId", business.field("taxId"));
        handles.put("newsletter", signUp.field("newsletter"));
        handles.put("businessNewsletter", business.field("newsletter"));
        handles.put("profile", schemas.get("profile"));
        handles.put("business", business);
        handles.put("checkout", schemas.get("checkout"));
        handles.put("register", schemas.get("register"));
        for (Map.Entry<String, SchemaHandle> entry : handles.entrySet()) {
            SchemaHandle handle = entry.getValue();
            JsonNode wanted = expected.get(entry.getKey());
            String name = entry.getKey();
            boolean object = handle.getRenderAs() == RenderAs.OBJECT;
            assertEquals(wanted.get("path").asText(), handle.getPath(), name);
            assertEquals(canonical(wanted.get("fieldKeys")), canonical(handle.getFieldKeys()), name + " fieldKeys");
            assertEquals(canonical(wanted.get("renderAs")), canonical(handle.getRenderAs() == null ? null : handle.getRenderAs().getValue()), name + " renderAs");
            assertEquals(canonical(wanted.get("reads")), canonical(handle.getReads()), name + " reads");
            assertEquals(canonical(wanted.get("annotations")), canonical(handle.getAnnotations()), name + " annotations");
            Object constraints;
            Object options;
            if (object) {
                Map<String, Object> byField = new LinkedHashMap<>();
                handle.getFieldConstraints().forEach((field, value) -> byField.put(field, constraintsOf(value)));
                constraints = byField;
                Map<String, Object> choices = new LinkedHashMap<>();
                handle.getFieldOptions().forEach((field, list) -> choices.put(field, optionsOf(list)));
                options = choices;
            } else {
                constraints = constraintsOf(handle.getConstraints());
                options = optionsOf(handle.getOptions());
            }
            assertEquals(canonical(wanted.get("constraints")), canonical(constraints), name + " constraints");
            assertEquals(canonical(wanted.get("options")), canonical(options), name + " options");
        }
    }

    private static Map<String, Object> constraintsOf(FieldConstraints constraints) {
        Map<String, Object> map = new LinkedHashMap<>();
        if (constraints.isRequired()) map.put("required", true);
        if (constraints.getMinLength() != null) map.put("minLength", constraints.getMinLength());
        if (constraints.getMaxLength() != null) map.put("maxLength", constraints.getMaxLength());
        if (constraints.getMin() != null) map.put("min", constraints.getMin());
        if (constraints.getMax() != null) map.put("max", constraints.getMax());
        if (constraints.getStep() != null) map.put("step", constraints.getStep());
        if (constraints.isMultiple()) map.put("multiple", true);
        return map;
    }

    private static List<Object> optionsOf(List<SchemaOption> options) {
        List<Object> list = new ArrayList<>();
        for (SchemaOption option : options) list.add(option.asMap());
        return list;
    }

    /** JSON text with keys sorted and numbers as JavaScript writes them, so values compare by what they mean. */
    private static String canonical(Object value) {
        Object plain = value instanceof JsonNode ? JSON.convertValue(value, Object.class) : value;
        return Json.stringify(sorted(plain));
    }

    private static Object sorted(Object value) {
        if (value instanceof Map) {
            Map<String, Object> sorted = new java.util.TreeMap<>();
            ((Map<?, ?>) value).forEach((key, item) -> sorted.put(String.valueOf(key), sorted(item)));
            return sorted;
        }
        if (value instanceof List) {
            List<Object> list = new ArrayList<>();
            for (Object item : (List<?>) value) list.add(sorted(item));
            return list;
        }
        return value;
    }
}

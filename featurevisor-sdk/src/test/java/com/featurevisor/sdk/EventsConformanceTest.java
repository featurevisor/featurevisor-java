package com.featurevisor.sdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Runs conformance/sdk-events.json: the keys of context_set and the segments of datafile_set. */
class EventsConformanceTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private JsonNode fixture() throws Exception {
        try (InputStream stream = getClass().getResourceAsStream("/conformance/sdk-events.json")) {
            JsonNode fixture = JSON.readTree(stream);
            assertEquals("featurevisor.sdk-events", fixture.get("kind").asText());
            assertEquals(1, fixture.get("schemaVersion").asInt());
            return fixture;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(JsonNode node) {
        return node == null || node.isNull() ? new HashMap<>() : JSON.convertValue(node, Map.class);
    }

    /** Event details read as JSON, with their lists sorted, since key order differs across platforms. */
    private static JsonNode unordered(Object details) {
        ObjectNode copy = JSON.valueToTree(details);
        for (String field : new String[] {"keys", "features", "variables", "segments"}) {
            if (copy.get(field) instanceof ArrayNode) copy.set(field, sorted((ArrayNode) copy.get(field)));
        }
        if (copy.get("sections") instanceof ObjectNode) {
            ObjectNode sections = (ObjectNode) copy.get("sections");
            sections.fieldNames().forEachRemaining(name -> sections.set(name, sorted((ArrayNode) sections.get(name))));
        }
        return copy;
    }

    private static ArrayNode sorted(ArrayNode items) {
        List<String> values = new ArrayList<>();
        items.forEach(item -> values.add(item.asText()));
        values.sort(null);
        ArrayNode result = JSON.createArrayNode();
        values.forEach(result::add);
        return result;
    }

    @Test
    void contextSetListsTheKeysItChanged() throws Exception {
        for (JsonNode testCase : fixture().get("contextCases")) {
            Featurevisor root = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
                .context(map(testCase.get("context")))
                .logLevel(FeaturevisorLogLevel.FATAL));
            ChildInstance child = root.spawn(map(testCase.get("childContext")));
            List<FeaturevisorEventDetails> events = new ArrayList<>();
            root.on(FeaturevisorEventName.CONTEXT_SET, events::add);
            child.on(FeaturevisorEventName.CONTEXT_SET, events::add);

            int index = 0;
            for (JsonNode operation : testCase.get("operations")) {
                events.clear();
                Map<String, Object> context = map(operation.get("context"));
                boolean replace = operation.get("replace").asBoolean();
                if ("child".equals(operation.get("target").asText())) child.setContext(context, replace);
                else root.setContext(context, replace);
                assertEquals(1, events.size(), testCase.get("name").asText() + ": operation " + index);
                assertEquals(unordered(operation.get("expect")), unordered(events.get(0)),
                    testCase.get("name").asText() + ": operation " + index);
                index++;
            }
        }
    }

    @Test
    void datafileSetListsTheSegmentsItChanged() throws Exception {
        for (JsonNode testCase : fixture().get("datafileCases")) {
            Featurevisor.FeaturevisorOptions options = new Featurevisor.FeaturevisorOptions()
                .logLevel(FeaturevisorLogLevel.FATAL);
            if (testCase.has("initial")) {
                options.datafileString(JSON.writeValueAsString(testCase.get("initial").get("datafile")));
            }
            Featurevisor f = Featurevisor.createFeaturevisor(options);
            List<FeaturevisorEventDetails> events = new ArrayList<>();
            f.on(FeaturevisorEventName.DATAFILE_SET, events::add);

            int index = 0;
            for (JsonNode operation : testCase.get("operations")) {
                events.clear();
                assertTrue(f.setDatafile(JSON.writeValueAsString(operation.get("datafile")),
                    operation.get("replace").asBoolean()));
                assertEquals(1, events.size(), testCase.get("name").asText() + ": operation " + index);
                assertEquals(unordered(operation.get("expect")), unordered(events.get(0)),
                    testCase.get("name").asText() + ": operation " + index);
                index++;
            }
        }
    }

    @Test
    void contextSetComparesJavaValuesAsAnApplicationReadsThem() {
        Map<String, Object> nested = new HashMap<>();
        nested.put("plan", "pro");
        Map<String, Object> initial = new HashMap<>();
        initial.put("age", 30);
        initial.put("big", 9007199254740993L);
        initial.put("beta", true);
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .context(initial)
            .logLevel(FeaturevisorLogLevel.FATAL));
        List<Object> keys = new ArrayList<>();
        f.on(FeaturevisorEventName.CONTEXT_SET, details -> keys.add(details.get("keys")));

        // An Integer and a Double holding 30 are the same number, and so are a Long and a BigInteger.
        f.setContext(Map.of("age", 30.0, "big", java.math.BigInteger.valueOf(9007199254740993L)));
        // A boolean is never a number.
        f.setContext(Map.of("beta", 1));
        // The same map given again may have been changed in place.
        f.setContext(Map.of("account", nested));
        nested.put("plan", "basic");
        f.setContext(Map.of("account", nested));

        assertEquals(List.of(), keys.get(0));
        assertEquals(List.of("beta"), keys.get(1));
        assertEquals(List.of("account"), keys.get(3));
    }

    @Test
    void contextSetWorksTheKeysOutOnlyForSomeoneWhoReadsThem() {
        List<FeaturevisorDiagnostic> diagnostics = new ArrayList<>();
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .logLevel(FeaturevisorLogLevel.DEBUG)
            .onDiagnostic(diagnostics::add));
        f.setContext(Map.of("country", "nl"));
        FeaturevisorDiagnostic contextSet = diagnostics.stream()
            .filter(diagnostic -> "context_set".equals(diagnostic.getCode())).findFirst().orElseThrow();
        assertEquals(List.of("country"), contextSet.getDetails().get("keys"));
    }
}

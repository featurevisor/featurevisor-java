package com.featurevisor.sdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** Runs conformance/sdk-sections.json: sections change no evaluation, and modules read them by entry. */
class SectionsConformanceTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private JsonNode fixture() throws Exception {
        try (InputStream stream = getClass().getResourceAsStream("/conformance/sdk-sections.json")) {
            JsonNode fixture = JSON.readTree(stream);
            assertEquals("featurevisor.sdk-sections", fixture.get("kind").asText());
            assertEquals(1, fixture.get("schemaVersion").asInt());
            return fixture;
        }
    }

    private static String datafileText(JsonNode datafile) throws Exception {
        return datafile.isTextual() ? datafile.asText() : JSON.writeValueAsString(datafile);
    }

    @Test
    void sectionsChangeNoEvaluation() throws Exception {
        for (JsonNode testCase : fixture().get("evaluationCases")) {
            Map<String, Object> context = JSON.convertValue(testCase.get("context"), Map.class);
            Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
                .datafileString(datafileText(testCase.get("datafile")))
                .context(context)
                .logLevel(FeaturevisorLogLevel.FATAL));
            for (int run = 0; run < 2; run++) {
                for (JsonNode result : testCase.get("results")) {
                    String method = result.get("method").asText();
                    JsonNode args = result.get("args");
                    Object actual;
                    switch (method) {
                        case "isEnabled": actual = f.isEnabled(args.get(0).asText()); break;
                        case "getVariation": actual = f.getVariation(args.get(0).asText()); break;
                        case "getVariable":
                            actual = args.size() == 1 ? f.getVariable(args.get(0).asText())
                                : f.getVariable(args.get(0).asText(), args.get(1).asText());
                            break;
                        default: throw new IllegalStateException("Unknown method " + method);
                    }
                    assertEquals(JSON.convertValue(result.get("value"), Object.class), actual,
                        testCase.get("name").asText() + ": " + method + " " + args);
                }
            }
        }
    }

    @Test
    void sectionsCarryThroughMergeAndReplace() throws Exception {
        for (JsonNode testCase : fixture().get("carriageCases")) {
            String name = testCase.get("name").asText();
            AtomicReference<FeaturevisorModuleApi> api = new AtomicReference<>();
            List<FeaturevisorEventDetails> events = new ArrayList<>();
            Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
                .datafileString(datafileText(testCase.get("initial").get("datafile")))
                .logLevel(FeaturevisorLogLevel.FATAL));
            f.addModule(new FeaturevisorModule("sections").setup(api::set));
            f.on(FeaturevisorEventName.DATAFILE_SET, details -> events.add(details));
            expect(name + " initially", api.get(), testCase.get("expectInitial"), null);

            int index = 0;
            for (JsonNode operation : testCase.get("operations")) {
                assertEquals("setDatafile", operation.get("action").asText());
                f.setDatafile(datafileText(operation.get("datafile")), operation.get("replace").asBoolean());
                expect(name + " after operation " + index++, api.get(), operation.get("expect"),
                    events.get(events.size() - 1));
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void expect(String name, FeaturevisorModuleApi api, JsonNode expected,
            FeaturevisorEventDetails details) {
        if (expected.has("sections")) {
            Map<String, List<String>> sections = (Map<String, List<String>>) details.get("sections");
            Map<String, JsonNode> wanted = JSON.convertValue(expected.get("sections"), Map.class);
            assertEquals(wanted.keySet(), sections.keySet(), name + ": sections");
            expected.get("sections").fields().forEachRemaining(entry ->
                assertEquals(unordered(entry.getValue()), new HashSet<>(sections.get(entry.getKey())),
                    name + ": changed entries of " + entry.getKey()));
        }
        if (expected.has("entryKeys")) {
            expected.get("entryKeys").fields().forEachRemaining(entry ->
                assertEquals(unordered(entry.getValue()), new HashSet<>(api.getEntryKeys(entry.getKey())),
                    name + ": entry keys of " + entry.getKey()));
        }
        if (expected.has("entries")) {
            for (JsonNode entry : expected.get("entries")) {
                Object actual = api.getEntry(entry.get("section").asText(), entry.get("key").asText());
                if (entry.get("value").isNull()) assertNull(actual, name + ": entry is absent");
                else assertEquals(JSON.convertValue(entry.get("value"), Object.class), actual, name + ": entry");
            }
        }
    }

    private static HashSet<String> unordered(JsonNode list) {
        HashSet<String> values = new HashSet<>();
        list.forEach(item -> values.add(item.asText()));
        return values;
    }

    @Test
    void decodingAndSerializingKeepSections() throws Exception {
        String text = "{\"schemaVersion\":\"4\",\"revision\":\"1\",\"segments\":{},\"features\":{},"
            + "\"variables\":{},\"schemas\":{\"signUp\":{\"hash\":\"s1\",\"type\":\"object\"}},\"note\":\"kept\"}";
        DatafileContent datafile = DatafileContent.fromJson(text);
        assertEquals(Collections.singleton("schemas"), datafile.getSections().keySet());
        assertEquals("s1", ((Map<?, ?>) datafile.getSection("schemas").get("signUp")).get("hash"));
        assertNull(datafile.getSection("note"));
        JsonNode written = JSON.readTree(datafile.toJson());
        assertEquals("kept", written.get("note").asText());
        assertTrue(written.get("schemas").has("signUp"));
        assertTrue(!written.has("sections") && !written.has("others"));

        // A datafile built in code carries a section set on it.
        AtomicReference<FeaturevisorModuleApi> api = new AtomicReference<>();
        DatafileContent built = new DatafileContent("4", "2");
        built.setSegments(new java.util.HashMap<>());
        built.setFeatures(new java.util.HashMap<>());
        built.setSection("schemas", Map.of("coupon", Map.of("hash", "c1")));
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafile(built).logLevel(FeaturevisorLogLevel.FATAL));
        f.addModule(new FeaturevisorModule("sections").setup(api::set));
        assertEquals(List.of("coupon"), api.get().getEntryKeys("schemas"));
    }
}

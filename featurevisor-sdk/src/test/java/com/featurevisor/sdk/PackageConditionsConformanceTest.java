package com.featurevisor.sdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * Runs conformance/sdk-package-conditions.json: conditions in a package evaluation, as packages
 * answer them. A case without {@code calls} matches twice and compares what both rounds report,
 * then again as JSON text with a fresh instance when its conditions are an object or a list. A
 * case with {@code calls} makes them in turn on one instance and one conditions object, changed
 * in place before each call where it gives a {@code patch}, as a package holding its own does.
 */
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
        assertEquals(3, fixture.get("schemaVersion").asInt());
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
            tests.add(DynamicTest.dynamicTest(name, () -> run(name, testCase, written, datafile, instanceContext)));
            // Conditions given as an object or a list answer the same as the JSON text Core
            // writes for them.
            if (!testCase.has("calls") && !written.isTextual()) {
                tests.add(DynamicTest.dynamicTest(name + ", as text", () ->
                    run(name + ", as text", testCase, JSON.getNodeFactory().textNode(JSON.writeValueAsString(written)),
                        datafile, instanceContext)));
            }
        }
        return tests.stream();
    }

    /** The scope's {@code read}: what a condition's {@code valueFrom} reads, or nothing, which is not null. */
    @TestFactory
    @SuppressWarnings("unchecked")
    Stream<DynamicTest> reads() throws Exception {
        JsonNode fixture = fixture();
        String datafile = JSON.writeValueAsString(fixture.get("datafile"));
        Map<String, Object> instanceContext = JSON.convertValue(fixture.get("context"), Map.class);
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode read : fixture.get("reads")) {
            tests.add(DynamicTest.dynamicTest(read.get("name").asText(), () -> {
                List<String> codes = new ArrayList<>();
                Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
                    .datafileString(datafile)
                    .context(instanceContext)
                    .logLevel(FeaturevisorLogLevel.WARN)
                    .onDiagnostic(diagnostic -> codes.add(diagnostic.getCode())));
                try {
                    if (read.has("module")) {
                        Map<String, Object> added = JSON.convertValue(read.get("module").get("context"), Map.class);
                        f.addModule(new FeaturevisorModule("context").beforeEvaluation(options -> {
                            Map<String, Object> merged = new HashMap<>(options.getContext());
                            merged.putAll(added);
                            return options.copy().context(merged);
                        }));
                    }
                    AtomicReference<FeaturevisorModuleApi> api = new AtomicReference<>();
                    f.addModule(new FeaturevisorModule("package").setup(api::set));
                    Map<String, Object> context = read.has("context") ? JSON.convertValue(read.get("context"), Map.class) : Map.of();
                    Map<String, Object> source = JSON.convertValue(read.get("source"), Map.class);
                    Object first = api.get().read(new PackageEvaluationRequest("schema", "subject").context(context),
                        scope -> scope.read(source));
                    Object second = api.get().read(new PackageEvaluationRequest("schema", "subject").context(context),
                        scope -> scope.read(source));
                    Object wanted = read.has("missing") ? ConditionReader.ABSENT : JSON.convertValue(read.get("expected"), Object.class);
                    assertEquals(canonical(wanted), canonical(first));
                    assertEquals(canonical(first), canonical(second));
                    List<String> expected = read.has("diagnostics") ? JSON.convertValue(read.get("diagnostics"), List.class) : List.of();
                    // Twice read, so each report comes twice.
                    List<String> twice = new ArrayList<>(expected);
                    twice.addAll(expected);
                    assertEquals(twice, codes);
                } finally {
                    f.close();
                }
            }));
        }
        return tests.stream();
    }

    private static String canonical(Object value) throws Exception {
        return value == ConditionReader.ABSENT ? "absent" : JSON.writeValueAsString(value);
    }

    @SuppressWarnings("unchecked")
    private static void run(String name, JsonNode testCase, JsonNode written, String datafile,
            Map<String, Object> instanceContext) throws Exception {
        // Any warning or error other than an unknown construct failed the case for another reason.
        List<String> others = new ArrayList<>();
        List<Map<String, Object>> reports = new ArrayList<>();
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile)
            .context(instanceContext)
            .logLevel(FeaturevisorLogLevel.WARN)
            .onDiagnostic(diagnostic -> {
                if (!Supported.CODE.equals(diagnostic.getCode())) {
                    others.add(diagnostic.getLevel() + " " + diagnostic.getCode());
                    return;
                }
                Map<String, Object> report = new LinkedHashMap<>();
                report.put("entityType", diagnostic.getDetails().get("entityType"));
                report.put("entityKey", diagnostic.getDetails().get("entityKey"));
                reports.add(report);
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
            Map<String, Object> input = testCase.has("input")
                ? JSON.convertValue(testCase.get("input"), Map.class)
                : null;
            // An absent key reads as nothing, which differs from null.
            ConditionReader read = path -> input != null && input.containsKey(path) ? input.get(path) : ConditionReader.ABSENT;
            List<String> byDefault = input != null ? List.of("input") : List.of();

            if (!testCase.has("calls")) {
                // A conditions object of its own, or the text, a segment key or a wildcard as written.
                Object conditions = JSON.convertValue(written, Object.class);
                Map<String, ConditionReader> readers = readers(byDefault, read);
                // Twice, so a cached answer is the answer, each in a package evaluation as a package makes one.
                for (int attempt = 0; attempt < 2; attempt++) {
                    assertEquals(testCase.get("expected").asBoolean(), match(api.get(), context, "subject", conditions, readers),
                        name + ", attempt " + attempt);
                }
                assertEquals(expectedReports(testCase.get("reports")), reports, name + ", reports");
            } else {
                // One conditions object the package keeps and changes, as a package holding its own may.
                Object conditions = JSON.convertValue(written, Object.class);
                int index = 0;
                for (JsonNode call : testCase.get("calls")) {
                    String label = name + ", call " + index++;
                    for (JsonNode patch : call.path("patch")) patch(conditions, patch.get("path"), patch.get("value"));
                    List<String> names = call.has("readers")
                        ? JSON.convertValue(call.get("readers"), List.class)
                        : byDefault;
                    reports.clear();
                    String key = call.has("key") ? call.get("key").asText() : "subject";
                    assertEquals(call.get("expected").asBoolean(), match(api.get(), context, key, conditions, readers(names, read)),
                        label);
                    assertEquals(expectedReports(call.get("reports")), reports, label + ", reports");
                }
            }
            assertEquals(List.of(), others, name + ", other warnings and errors");
        } finally {
            f.close();
        }
    }

    private static boolean match(FeaturevisorModuleApi api, Map<String, Object> context, String key, Object conditions,
            Map<String, ConditionReader> readers) {
        return api.read(new PackageEvaluationRequest("schema", key).context(context),
            scope -> scope.matchConditions(conditions, readers));
    }

    /** The named readers in the order given, each reading {@code input}. */
    private static Map<String, ConditionReader> readers(List<String> names, ConditionReader read) {
        Map<String, ConditionReader> readers = new LinkedHashMap<>();
        for (String name : names) readers.put(name, read);
        return readers;
    }

    /** Sets the value at the path in the decoded conditions, in place. */
    @SuppressWarnings("unchecked")
    private static void patch(Object conditions, JsonNode path, JsonNode value) {
        Object target = conditions;
        for (int index = 0; index < path.size() - 1; index++) {
            JsonNode step = path.get(index);
            target = step.isInt() ? ((List<Object>) target).get(step.asInt()) : ((Map<String, Object>) target).get(step.asText());
        }
        JsonNode last = path.get(path.size() - 1);
        Object replacement = JSON.convertValue(value, Object.class);
        if (last.isInt()) ((List<Object>) target).set(last.asInt(), replacement);
        else ((Map<String, Object>) target).put(last.asText(), replacement);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> expectedReports(JsonNode reports) {
        return reports == null ? List.of() : JSON.convertValue(reports, List.class);
    }
}

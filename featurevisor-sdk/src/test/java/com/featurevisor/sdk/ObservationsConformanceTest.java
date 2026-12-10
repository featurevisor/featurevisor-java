package com.featurevisor.sdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * Runs conformance/sdk-observations.json: what a module's {@code observeEvaluation} sees, with
 * the modules each case describes as data, and the calls it makes in turn on one instance.
 */
class ObservationsConformanceTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static JsonNode fixture() throws Exception {
        try (InputStream stream = ObservationsConformanceTest.class.getResourceAsStream("/conformance/sdk-observations.json")) {
            return JSON.readTree(stream);
        }
    }

    /** Refuses a fixture of another kind or version before any case runs. */
    private static JsonNode known(JsonNode fixture) {
        assertEquals("featurevisor.sdk-observations", fixture.get("kind").asText(), "fixture kind");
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
        // Every module the case describes is read before any is added, so one this runner
        // cannot build fails the case here rather than inside an evaluation.
        List<FeaturevisorModule> modules = new ArrayList<>();
        int index = 0;
        for (JsonNode spec : testCase.path("modules")) modules.add(moduleOf(spec, index++));
        List<String> observeContext = new ArrayList<>();
        for (JsonNode key : testCase.path("observeContext")) observeContext.add(key.asText());

        List<Map<String, Object>> observations = new ArrayList<>();
        List<Map<String, Object>> afterEvaluation = new ArrayList<>();
        List<String> diagnostics = Collections.synchronizedList(new ArrayList<>());
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(JSON.writeValueAsString(fixture.get("datafile")))
            .context(JSON.convertValue(fixture.get("context"), Map.class))
            .logLevel(FeaturevisorLogLevel.ERROR)
            .onDiagnostic(diagnostic -> {
                if (diagnostic.getLevel() == FeaturevisorLogLevel.ERROR || diagnostic.getLevel() == FeaturevisorLogLevel.FATAL) {
                    diagnostics.add(diagnostic.getCode());
                }
            }));
        try {
            for (FeaturevisorModule module : modules) assertAdded(f.addModule(module), name);
            assertAdded(f.addModule(new FeaturevisorModule("recorder")
                .afterEvaluation((evaluation, options) -> {
                    Map<String, Object> seen = new LinkedHashMap<>();
                    seen.put("type", evaluation.getType());
                    seen.put("key", evaluation.getKey());
                    afterEvaluation.add(seen);
                    return evaluation;
                })
                .observeEvaluation((evaluation, options) ->
                    observations.add(observed(evaluation, options, observeContext)))), name);
            AtomicReference<FeaturevisorModuleApi> api = new AtomicReference<>();
            assertAdded(f.addModule(new FeaturevisorModule("package").setup(api::set)), name);

            int number = 0;
            for (JsonNode call : testCase.get("calls")) {
                String label = name + ", call " + number++ + " " + call.get("method").asText();
                Object value = call(f, api.get(), fixture, call);
                if (call.has("value")) assertEquals(canonical(call.get("value")), canonical(JSON.valueToTree(value)), label);
            }

            assertEquals(canonical(testCase.get("observations")), canonical(JSON.valueToTree(observations)), name + ", observations");
            if (testCase.has("afterEvaluation")) {
                assertEquals(canonical(testCase.get("afterEvaluation")), canonical(JSON.valueToTree(afterEvaluation)),
                    name + ", afterEvaluation");
            }
            List<String> expected = new ArrayList<>();
            for (JsonNode code : testCase.path("diagnostics")) expected.add(code.asText());
            assertEquals(expected, new ArrayList<>(diagnostics), name + ", diagnostics");
        } finally {
            f.close();
        }
    }

    private static void assertAdded(Runnable remove, String name) {
        assertTrue(remove != null, name + ", a module was not added");
    }

    @SuppressWarnings("unchecked")
    private static Object call(Featurevisor f, FeaturevisorModuleApi api, JsonNode fixture, JsonNode call) throws Exception {
        String method = call.get("method").asText();
        List<Object> args = call.has("args") ? JSON.convertValue(call.get("args"), List.class) : List.of();
        switch (method) {
            case "setDatafile": {
                ObjectNode datafile = fixture.get("datafile").deepCopy();
                datafile.put("revision", call.get("revision").asText());
                assertTrue(f.setDatafile(JSON.writeValueAsString(datafile), true), "setDatafile");
                return null;
            }
            case "evaluate":
            case "read":
                return entry(api, method, call.get("entry"));
            default:
                break;
        }
        // A call's options come after its keys and its context, an empty context when args give none.
        Featurevisor.OverrideOptions options = call.has("options") ? optionsOf(call.get("options")) : null;
        List<Object> keys = new ArrayList<>();
        Map<String, Object> context = new HashMap<>();
        for (Object arg : args) {
            if (arg instanceof String) keys.add(arg);
            else if (arg instanceof Map) context = (Map<String, Object>) arg;
        }
        if (options != null && (method.equals("getVariation") || method.equals("getVariable"))) {
            Object target = call.has("child") ? f.spawn(JSON.convertValue(call.get("child"), Map.class)) : f;
            try {
                if (target instanceof ChildInstance) {
                    ChildInstance child = (ChildInstance) target;
                    if (method.equals("getVariation")) return child.getVariation((String) keys.get(0), context, options);
                    return keys.size() > 1 ? child.getVariable((String) keys.get(0), (String) keys.get(1), context, options)
                        : child.getVariable((String) keys.get(0), context, options);
                }
                if (method.equals("getVariation")) return f.getVariation((String) keys.get(0), context, options);
                return keys.size() > 1 ? f.getVariable((String) keys.get(0), (String) keys.get(1), context, options)
                    : f.getVariable((String) keys.get(0), context, options);
            } finally {
                if (target instanceof ChildInstance) ((ChildInstance) target).close();
            }
        }
        if (options != null) throw new IllegalArgumentException("Options for " + method);
        if (call.has("child")) {
            ChildInstance child = f.spawn(JSON.convertValue(call.get("child"), Map.class));
            try {
                switch (method) {
                    case "isEnabled": return child.isEnabled((String) args.get(0));
                    case "getVariation": return child.getVariation((String) args.get(0));
                    case "getVariable":
                        return args.size() > 1 ? child.getVariable((String) args.get(0), (String) args.get(1))
                            : child.getVariable((String) args.get(0), (Map<String, Object>) null, null);
                    case "getFeatureEvaluations":
                        return child.getFeatureEvaluations((Map<String, Object>) args.get(0), (List<String>) args.get(1));
                    case "getVariableEvaluations":
                        return child.getVariableEvaluations((Map<String, Object>) args.get(0), (List<String>) args.get(1), null);
                    default: throw new IllegalArgumentException("Unknown call " + method);
                }
            } finally {
                child.close();
            }
        }
        switch (method) {
            case "isEnabled": return f.isEnabled((String) args.get(0));
            case "getVariation": return f.getVariation((String) args.get(0));
            case "getVariable":
                return args.size() > 1 ? f.getVariable((String) args.get(0), (String) args.get(1)) : f.getVariable((String) args.get(0));
            case "getFeatureEvaluations":
                return f.getFeatureEvaluations((Map<String, Object>) args.get(0), (List<String>) args.get(1));
            case "getVariableEvaluations":
                return f.getVariableEvaluations((Map<String, Object>) args.get(0), (List<String>) args.get(1), null);
            default: throw new IllegalArgumentException("Unknown call " + method);
        }
    }

    /** The getter's options: only the two defaults the fixture may pass. */
    private static Featurevisor.OverrideOptions optionsOf(JsonNode options) {
        knownKeys(options, Set.of("defaultVariationValue", "defaultVariableValue"), "options key");
        Featurevisor.OverrideOptions result = new Featurevisor.OverrideOptions();
        if (options.has("defaultVariationValue")) result.defaultVariationValue(options.get("defaultVariationValue").asText());
        if (options.has("defaultVariableValue")) result.defaultVariableValue(JSON.convertValue(options.get("defaultVariableValue"), Object.class));
        return result;
    }

    /**
     * A package's {@code evaluate} or {@code read} of the entry. {@code evaluate}'s callback
     * answers whether the conditions matched, and the scope's region, and with {@code catch}
     * catches a condition's failure, then matches {@code then}, catching again.
     */
    private static Object entry(FeaturevisorModuleApi api, String method, JsonNode entry) {
        PackageEvaluationRequest request = new PackageEvaluationRequest(entry.get("type").asText(), entry.get("key").asText());
        Object conditions = JSON.convertValue(entry.get("conditions"), Object.class);
        if (method.equals("read")) return api.read(request, scope -> scope.matchConditions(conditions));
        boolean catches = entry.path("catch").asBoolean(false);
        Object then = entry.has("then") ? JSON.convertValue(entry.get("then"), Object.class) : null;
        Evaluation evaluation = api.evaluate(request, scope -> {
            Boolean matched = null;
            if (catches) {
                try {
                    matched = scope.matchConditions(conditions);
                } catch (RuntimeException failed) {
                    // The callback catches, and still cannot answer in part.
                }
                try {
                    if (then != null) scope.matchConditions(then);
                } catch (RuntimeException failed) {
                    // Every condition after a failure fails too.
                }
            } else {
                matched = scope.matchConditions(conditions);
            }
            Map<String, Object> details = new LinkedHashMap<>();
            if (matched != null) details.put("matched", matched);
            Object region = scope.getContext().get("region");
            if (region != null) details.put("region", region);
            return new PackageAnswer("answered", details);
        });
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("type", evaluation.getType());
        value.put("key", evaluation.getKey());
        value.put("reason", evaluation.getReason());
        if (!Evaluation.REASON_ERROR.equals(evaluation.getReason())) value.put("details", evaluation.getDetails());
        return value;
    }

    /** What an observation records: the envelope, the getter's value or the package's details, and context asked for. */
    private static Map<String, Object> observed(Evaluation evaluation, ObserveEvaluationOptions options, List<String> keys) {
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("type", evaluation.getType());
        record.put("key", evaluation.getKey());
        record.put("source", options.getSource());
        record.put("reason", evaluation.getReason());
        switch (evaluation.getType()) {
            case Evaluation.TYPE_FLAG:
                if (evaluation.getEnabled() != null) record.put("value", evaluation.getEnabled());
                break;
            case Evaluation.TYPE_VARIATION:
                if (evaluation.getVariationValue() != null) record.put("value", evaluation.getVariationValue());
                else if (evaluation.getVariation() != null) record.put("value", evaluation.getVariation().getValue());
                break;
            case Evaluation.TYPE_VARIABLE:
                if (evaluation.hasVariableValue()) record.put("value", evaluation.getVariableValue());
                break;
            default:
                if (evaluation.getDetails() != null) record.put("value", evaluation.getDetails());
        }
        if (!keys.isEmpty()) {
            Map<String, Object> context = new LinkedHashMap<>();
            // A key the context lacks stays absent, never null.
            for (String key : keys) {
                if (options.getContext().containsKey(key)) context.put(key, options.getContext().get(key));
            }
            record.put("context", context);
        }
        return record;
    }

    /** What each module part of the fixture may hold, so a part or a key this runner does not know fails the case. */
    private static final Map<String, Set<String>> MODULE_PARTS = Map.of(
        "beforeEvaluation", Set.of("context", "throwFor", "featureKey"),
        "afterEvaluation", Set.of("type", "set", "throwFor"),
        "bucketKey", Set.of("throws"),
        "observeEvaluation", Set.of("throws"));

    /** Refuses a key the runner does not know. */
    private static void knownKeys(JsonNode node, Set<String> known, String where) {
        for (Iterator<String> names = node.fieldNames(); names.hasNext();) {
            String name = names.next();
            if (!known.contains(name)) throw new IllegalArgumentException("Unknown " + where + " " + name);
        }
    }

    /** A module that behaves as the fixture describes it, or a failure naming what this runner cannot build. */
    @SuppressWarnings("unchecked")
    private static FeaturevisorModule moduleOf(JsonNode spec, int index) {
        knownKeys(spec, MODULE_PARTS.keySet(), "module part");
        for (Iterator<Map.Entry<String, JsonNode>> parts = spec.fields(); parts.hasNext();) {
            Map.Entry<String, JsonNode> part = parts.next();
            knownKeys(part.getValue(), MODULE_PARTS.get(part.getKey()), part.getKey() + " key");
        }
        FeaturevisorModule module = new FeaturevisorModule("case-module-" + index);
        JsonNode before = spec.get("beforeEvaluation");
        if (before != null) {
            Map<String, Object> added = before.has("context") ? JSON.convertValue(before.get("context"), Map.class) : null;
            JsonNode throwFor = before.get("throwFor");
            if (throwFor != null) knownKeys(throwFor, Set.of("type", "key"), "throwFor key");
            // A map from a feature key to the one to evaluate instead.
            Map<String, String> redirects = before.has("featureKey") ? JSON.convertValue(before.get("featureKey"), Map.class) : Map.of();
            module.beforeEvaluation(options -> {
                String featureKey = options.getFeatureKey();
                if (throwFor != null) {
                    String key = featureKey != null ? featureKey : options.isGlobalVariable() ? options.getVariableKey() : options.getKey();
                    if (throwFor.get("type").asText().equals(options.getType()) && throwFor.get("key").asText().equals(key)) {
                        throw new IllegalStateException("module failed");
                    }
                }
                EvaluateOptions next = options;
                if (added != null) {
                    Map<String, Object> context = new HashMap<>(next.getContext());
                    context.putAll(added);
                    next = next.copy().context(context);
                }
                String redirect = featureKey != null ? redirects.get(featureKey) : null;
                if (redirect != null) next = next.copy().featureKey(redirect);
                return next;
            });
        }
        JsonNode after = spec.get("afterEvaluation");
        if (after != null) {
            String type = after.has("type") ? after.get("type").asText() : null;
            JsonNode throwFor = after.get("throwFor");
            if (throwFor != null) knownKeys(throwFor, Set.of("type", "key"), "throwFor key");
            List<BiConsumer<Evaluation, JsonNode>> sets = new ArrayList<>();
            List<JsonNode> values = new ArrayList<>();
            if (after.has("set")) {
                for (Iterator<Map.Entry<String, JsonNode>> fields = after.get("set").fields(); fields.hasNext();) {
                    Map.Entry<String, JsonNode> field = fields.next();
                    sets.add(setter(field.getKey()));
                    values.add(field.getValue());
                }
            }
            module.afterEvaluation((evaluation, options) -> {
                if (throwFor != null && throwFor.get("type").asText().equals(evaluation.getType())
                        && throwFor.get("key").asText().equals(evaluation.getKey())) {
                    throw new IllegalStateException("module failed");
                }
                if (type == null || !type.equals(evaluation.getType())) return evaluation;
                Evaluation changed = evaluation.copy();
                for (int at = 0; at < sets.size(); at++) sets.get(at).accept(changed, values.get(at));
                return changed;
            });
        }
        JsonNode bucketKey = spec.get("bucketKey");
        if (bucketKey != null && bucketKey.get("throws").asBoolean()) {
            module.bucketKey(options -> {
                throw new IllegalStateException("bucketKey failed");
            });
        }
        JsonNode observe = spec.get("observeEvaluation");
        if (observe != null && observe.get("throws").asBoolean()) {
            module.observeEvaluation((evaluation, options) -> {
                throw new IllegalStateException("observer failed");
            });
        }
        return module;
    }

    /** Sets one field of an evaluation as an {@code afterEvaluation} in the fixture does. */
    private static BiConsumer<Evaluation, JsonNode> setter(String field) {
        switch (field) {
            case "enabled": return (evaluation, value) -> evaluation.setEnabled(value.asBoolean());
            case "reason": return (evaluation, value) -> evaluation.setReason(value.asText());
            case "variationValue": return (evaluation, value) -> evaluation.setVariationValue(value.asText());
            case "variableValue": return (evaluation, value) -> evaluation.setVariableValue(JSON.convertValue(value, Object.class));
            case "details": return (evaluation, value) -> evaluation.setDetails(JSON.convertValue(value, Object.class));
            default: throw new IllegalArgumentException("Cannot set " + field);
        }
    }

    /** JSON with object keys sorted and every number as a double, so 5 and 5.0 compare equal. */
    static String canonical(JsonNode node) {
        return String.valueOf(canonicalNode(node));
    }

    private static JsonNode canonicalNode(JsonNode node) {
        if (node == null || node.isMissingNode()) return JSON.nullNode();
        if (node.isObject()) {
            Map<String, JsonNode> sorted = new TreeMap<>();
            node.fields().forEachRemaining(field -> sorted.put(field.getKey(), canonicalNode(field.getValue())));
            ObjectNode copy = JSON.createObjectNode();
            sorted.forEach(copy::set);
            return copy;
        }
        if (node.isArray()) {
            ArrayNode copy = JSON.createArrayNode();
            node.forEach(item -> copy.add(canonicalNode(item)));
            return copy;
        }
        if (node.isNumber()) return JSON.getNodeFactory().numberNode(node.doubleValue());
        return node;
    }
}

package com.featurevisor.sdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The unknown check, as the JavaScript SDK's supported.spec.ts pins it, and the edges around it. */
class SupportedTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static Object json(String text) throws Exception {
        return JSON.readValue(text, Object.class);
    }

    private static String find(String text) throws Exception {
        return Supported.find(json(text), null);
    }

    @Test
    void knowsEveryShapeAReleasedCliWrites() throws Exception {
        for (String conditions : List.of(
            "\"*\"",
            "\"dutch\"",
            "null",
            "[]",
            "{\"attribute\":\"country\",\"operator\":\"equals\",\"value\":\"nl\"}",
            "{\"attribute\":\"email\",\"operator\":\"matches\",\"value\":\"^a\",\"regexFlags\":\"i\"}",
            "{\"variable\":\"plans\",\"path\":[\"pro\",\"seats\"],\"operator\":\"greaterThan\",\"value\":3}",
            "{\"feature\":\"plan\",\"variable\":\"seats\",\"operator\":\"equals\",\"value\":5}",
            "{\"feature\":\"checkout\",\"enabled\":false,\"variation\":\"b\"}",
            "{\"and\":[{\"or\":[\"dutch\",{\"not\":[{\"attribute\":\"a\",\"operator\":\"exists\"}]}]}]}",
            // Group values that are not lists keep the answers they have always had.
            "{\"not\":\"dutch\"}")) {
            assertNull(find(conditions), conditions);
        }
    }

    @Test
    void knowsEverySourceAndItsModifiers() throws Exception {
        for (String from : List.of(
            "{\"attribute\":\"billingCountry\"}",
            "{\"variable\":\"freeShippingThreshold\"}",
            "{\"variable\":\"plans\",\"path\":[\"pro\",\"seats\"]}",
            "{\"feature\":\"expressShipping\",\"variable\":\"minimumOrder\"}",
            "{\"feature\":\"expressShipping\",\"variable\":\"limits\",\"path\":[\"minimum\"]}")) {
            assertNull(find("{\"attribute\":\"cartTotal\",\"operator\":\"lessThan\",\"valueFrom\":" + from + "}"), from);
            assertNull(find("{\"variable\":\"x\",\"operator\":\"lessThan\",\"valueFrom\":" + from + "}"), from);
        }
    }

    @Test
    void namesTheFirstConstructItDoesNotKnow() throws Exception {
        assertEquals("operator atLeast", find("{\"attribute\":\"a\",\"operator\":\"atLeast\",\"value\":1}"));
        assertEquals("comparison operator,session", find("[{\"session\":\"pages\",\"operator\":\"equals\"}]"));
        // The first unknown key is named in code point order, whatever order the record keeps its keys in.
        assertEquals("key beta", find("{\"and\":[],\"gamma\":1,\"beta\":2}"));
        assertEquals("key strict", find("{\"attribute\":\"a\",\"operator\":\"exists\",\"strict\":true}"));
        assertEquals("key label", find("{\"and\":[],\"label\":\"x\"}"));
        assertEquals("key operator", find("{\"not\":[{\"feature\":\"f\",\"operator\":\"equals\",\"value\":true}]}"));
        // A group holds exactly one of and, or and not.
        assertEquals("key or", find("{\"and\":[],\"or\":[]}"));
        // An object naming no kind at all.
        assertEquals("comparison ", find("{}"));
        // A feature's source needs its variable, every source names its read as text, and each
        // source takes only its own modifiers.
        assertEquals("valueFrom feature", find("{\"attribute\":\"a\",\"operator\":\"equals\",\"valueFrom\":{\"feature\":\"f\"}}"));
        assertEquals("valueFrom attribute", find("{\"attribute\":\"a\",\"operator\":\"equals\",\"valueFrom\":{\"attribute\":1}}"));
        assertEquals("valueFrom attribute,path", find("{\"attribute\":\"a\",\"operator\":\"equals\",\"valueFrom\":{\"attribute\":\"b\",\"path\":[\"c\"]}}"));
        assertEquals("valueFrom attribute,variable", find("{\"attribute\":\"a\",\"operator\":\"equals\",\"valueFrom\":{\"attribute\":\"b\",\"variable\":\"c\"}}"));
        assertEquals("valueFrom ", find("{\"attribute\":\"a\",\"operator\":\"equals\",\"valueFrom\":null}"));
        assertEquals("valueFrom ", find("{\"attribute\":\"a\",\"operator\":\"equals\",\"valueFrom\":\"b\"}"));
        // A flag leaf takes no valueFrom.
        assertEquals("key valueFrom", find("{\"feature\":\"f\",\"enabled\":true,\"valueFrom\":{\"attribute\":\"b\"}}"));
        // A leaf's kind is the first of attribute, variable and feature, so a second kind is an unknown key.
        assertEquals("key variable", find("{\"attribute\":\"a\",\"variable\":\"v\",\"operator\":\"exists\"}"));
    }

    @Test
    void knowsAPackagesReadsOnlyThroughItsReaders() throws Exception {
        Map<String, ConditionReader> readers = Map.of("input", path -> ConditionReader.ABSENT);
        Object leaf = json("{\"input\":\"email\",\"operator\":\"equals\",\"valueFrom\":{\"input\":\"confirm\"}}");
        assertNull(Supported.find(leaf, readers));
        assertEquals("comparison input,operator,valueFrom", Supported.find(leaf, null));
        assertEquals("valueFrom session", Supported.find(json(
            "{\"input\":\"email\",\"operator\":\"equals\",\"valueFrom\":{\"session\":\"email\"}}"), readers));
        assertEquals("valueFrom input,trim", Supported.find(json(
            "{\"input\":\"email\",\"operator\":\"equals\",\"valueFrom\":{\"input\":\"confirm\",\"trim\":true}}"), readers));
        // An attribute and a variable can read a package's input on their other side.
        assertNull(Supported.find(json("{\"attribute\":\"country\",\"operator\":\"equals\",\"valueFrom\":{\"input\":\"country\"}}"), readers));
        assertEquals("valueFrom input", Supported.find(json("{\"attribute\":\"country\",\"operator\":\"equals\",\"valueFrom\":{\"input\":\"country\"}}"), null));
        // A reader's leaf takes no path.
        assertEquals("key path", Supported.find(json("{\"input\":\"email\",\"path\":[\"a\"],\"operator\":\"exists\"}"), readers));
    }

    /** Every shortcut answers as the walk does, for the shapes each one covers and those beside them. */
    @Test
    void shortcutsAnswerAsTheWalkDoes() throws Exception {
        List<Map<String, ConditionReader>> readerSets = new ArrayList<>();
        readerSets.add(null);
        readerSets.add(Map.of());
        for (String name : List.of("input", "operator", "value", "valueFrom", "and", "attribute", "regexFlags")) {
            readerSets.add(Map.of(name, path -> ConditionReader.ABSENT));
        }
        readerSets.add(Map.of("input", path -> ConditionReader.ABSENT, "session", path -> ConditionReader.ABSENT));
        // In this order, so the first reader is not the one named like a key this SDK reads.
        Map<String, ConditionReader> inputThenValue = new java.util.LinkedHashMap<>();
        inputThenValue.put("input", path -> ConditionReader.ABSENT);
        inputThenValue.put("value", path -> ConditionReader.ABSENT);
        readerSets.add(inputThenValue);
        for (String text : List.of(
            // The shapes the shortcuts take.
            "{\"attribute\":\"a\",\"operator\":\"equals\",\"value\":1}",
            "{\"attribute\":\"a\",\"operator\":\"exists\"}",
            "{\"variable\":\"v\",\"operator\":\"equals\",\"value\":1}",
            "{\"input\":\"email\",\"operator\":\"equals\",\"value\":\"x\"}",
            "{\"and\":[{\"attribute\":\"a\",\"operator\":\"exists\"}]}",
            "{\"or\":[{\"input\":\"email\",\"operator\":\"exists\"}]}",
            "{\"not\":[{\"attribute\":\"a\",\"operator\":\"atLeast\",\"value\":1}]}",
            "{\"and\":null}", "{\"or\":\"dutch\"}", "{\"not\":5}",
            // Beside them: an extra unknown key, an unknown or a non text operator, no value with three keys.
            "{\"attribute\":\"a\",\"operator\":\"equals\",\"strict\":true}",
            "{\"attribute\":\"a\",\"operator\":\"atLeast\",\"value\":1}",
            "{\"attribute\":\"a\",\"operator\":5,\"value\":1}",
            "{\"attribute\":\"a\",\"operator\":null}",
            "{\"attribute\":\"a\",\"variable\":\"v\",\"operator\":\"exists\"}",
            "{\"attribute\":\"a\",\"variable\":\"v\",\"value\":1}",
            "{\"feature\":\"f\",\"operator\":\"equals\",\"value\":true}",
            "{\"feature\":\"f\",\"variable\":\"v\",\"operator\":\"exists\"}",
            "{\"input\":\"email\",\"operator\":\"equals\",\"valueFrom\":{\"input\":\"x\"}}",
            "{\"value\":\"email\",\"operator\":\"equals\",\"valueFrom\":\"x\"}",
            "{\"valueFrom\":\"email\",\"operator\":\"equals\",\"value\":\"x\"}",
            "{\"and\":\"x\",\"operator\":\"equals\",\"value\":\"x\"}",
            "{\"regexFlags\":\"i\",\"operator\":\"equals\",\"value\":\"x\"}",
            "{\"session\":\"pages\",\"operator\":\"equals\",\"value\":1}",
            // A reader named value is this leaf's kind when its key comes first.
            "{\"value\":\"x\",\"operator\":\"equals\",\"input\":\"email\"}",
            "{\"operator\":\"equals\",\"value\":1}",
            "{\"and\":[],\"or\":[]}", "{\"label\":\"x\"}", "{}")) {
            Object conditions = json(text);
            for (Map<String, ConditionReader> readers : readerSets) agree(conditions, readers);
        }
        // Random records of every size from keys the SDK knows and some it does not, in maps of
        // several kinds as a package might build them in code, nested in groups and lists.
        java.util.Random random = new java.util.Random(20261208);
        List<String> keys = List.of("attribute", "variable", "feature", "operator", "value", "valueFrom",
            "regexFlags", "path", "enabled", "variation", "and", "or", "not", "input", "session", "strict");
        List<Object> operators = Arrays.asList("equals", "notIn", "atLeast", 5, null, "");
        for (int run = 0; run < 100_000; run++) {
            Object conditions = record(random, keys, operators, 0);
            for (Map<String, ConditionReader> readers : readerSets) agree(conditions, readers);
        }
    }

    /** Asserts that the check with shortcuts names what the walk names. */
    private static void agree(Object conditions, Map<String, ConditionReader> readers) {
        assertEquals(Supported.findKeyByKey(conditions, readers), Supported.find(conditions, readers),
            conditions + " with " + (readers == null ? null : readers.keySet()));
    }

    private static Object record(java.util.Random random, List<String> keys, List<Object> operators, int depth) {
        int size = random.nextInt(5);
        Map<Object, Object> record = random.nextInt(3) == 0 ? new HashMap<>() : new java.util.LinkedHashMap<>();
        if (random.nextBoolean()) {
            // Near a plain comparison: a kind, an operator and perhaps a value, with perhaps a key more.
            record.put(List.of("attribute", "variable", "input", "feature", "session").get(random.nextInt(5)), "x");
            record.put("operator", operators.get(random.nextInt(operators.size())));
            if (random.nextInt(3) > 0) record.put("value", "x");
            size = random.nextInt(3) == 0 ? 1 : 0;
        }
        for (int index = 0; index < size; index++) {
            String key = keys.get(random.nextInt(keys.size()));
            Object value;
            switch (key) {
                case "operator": value = operators.get(random.nextInt(operators.size())); break;
                case "and": case "or": case "not":
                    value = depth < 3 && random.nextInt(4) > 0
                        ? Arrays.asList(record(random, keys, operators, depth + 1), record(random, keys, operators, depth + 1))
                        : random.nextBoolean() ? "dutch" : null;
                    break;
                case "valueFrom":
                    value = random.nextInt(4) == 0 ? "x" : Map.of(keys.get(random.nextInt(keys.size())), "x");
                    break;
                default: value = random.nextInt(8) == 0 ? null : "x";
            }
            record.put(key, value);
        }
        if (random.nextInt(40) == 0) record.put(null, "x");
        // Some records as immutable maps, which refuse null keys and values.
        if (random.nextInt(4) == 0 && !record.containsKey(null) && !record.containsValue(null)) return Map.copyOf(record);
        return random.nextInt(6) == 0 ? Arrays.asList(record, "dutch") : record;
    }

    @Test
    void readsMapsBuiltInCode() {
        Map<String, Object> leaf = new HashMap<>();
        leaf.put("attribute", "a");
        leaf.put("operator", "exists");
        leaf.put(null, "x");
        assertEquals("key null", Supported.find(leaf, null));
        assertNull(Supported.find(Arrays.asList(Map.of("attribute", "a", "operator", "exists"), null), null));
    }
}

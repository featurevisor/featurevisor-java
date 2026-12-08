package com.featurevisor.sdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.databind.ObjectMapper;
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
        assertEquals("comparison session,operator", find("[{\"session\":\"pages\",\"operator\":\"equals\"}]"));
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

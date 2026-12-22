package com.featurevisor.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.Test;

/** How a schema spec's expected constraints are compared with those a provider found. */
class SchemaConstraintsTest {
    @Test
    void aPathThatNamesNoFieldFailsWithoutComparing() throws Exception {
        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("path", List.of("nmae"));
        expected.put("required", false);
        List<String> messages = new ArrayList<>();
        Method compare = CLI.class.getDeclaredMethod("compareConstraints", Map.class, List.class, BiConsumer.class);
        compare.setAccessible(true);
        BiConsumer<String, Object[]> fail = (message, values) -> messages.add(message);
        compare.invoke(new CLI(), Map.of("expectedConstraints", List.of(expected)), Arrays.asList((Object) null), fail);
        assertEquals(List.of("The constraints differ from expectedConstraints:\n       [\"nmae\"] names no field"), messages);
    }
}

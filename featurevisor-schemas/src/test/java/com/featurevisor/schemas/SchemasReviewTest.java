package com.featurevisor.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.featurevisor.sdk.Featurevisor;
import com.featurevisor.sdk.FeaturevisorLogLevel;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Test;

/** What the deep review of 18 December 2026 found: what a request names, a datafile set again, and an error before a check. */
class SchemasReviewTest {
    private static String datafile(String schemas) {
        return "{\"schemaVersion\":\"4\",\"revision\":\"1\",\"segments\":{},\"features\":{},\"variables\":{},\"schemas\":" + schemas + "}";
    }

    private static Featurevisor instance(String schemas) {
        return Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile(schemas)).logLevel(FeaturevisorLogLevel.FATAL));
    }

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) map.put((String) pairs[index], pairs[index + 1]);
        return map;
    }

    private static int parsedPaths() throws Exception {
        Field field = Paths.class.getDeclaredField("PARSED");
        field.setAccessible(true);
        return ((Map<?, ?>) field.get(null)).size();
    }

    @Test
    void aLongNameIsNeitherKeptNorParsedWhenItHasMoreStepsThanAnyForm() throws Exception {
        Schemas s = Schemas.create(instance("{\"f\":{\"hash\":\"a\",\"type\":\"object\",\"properties\":{\"k\":{\"type\":\"string\"}}}}"));
        int before = parsedPaths();
        StringBuilder name = new StringBuilder("k");
        for (int index = 0; index < 100_000; index++) name.append(".a");
        for (int index = 0; index < 50; index++) {
            Map<String, List<String>> data = new LinkedHashMap<>();
            data.put(name + String.valueOf(index), List.of("1"));
            data.put("k", List.of("x"));
            assertEquals(map("k", "x"), s.get("f").fromFormData(data));
        }
        // A long name with few steps is read, and not kept.
        StringBuilder wide = new StringBuilder("k");
        for (int index = 0; index < 5000; index++) wide.append('z');
        Map<String, List<String>> data = new LinkedHashMap<>();
        data.put(wide.toString(), List.of("1"));
        s.get("f").fromFormData(data);
        assertEquals(before + 1, parsedPaths());
        for (int index = 0; index < 20; index++) {
            String path = wide.toString() + index;
            assertNotSame(s.get("f").field(path), s.get("f").field(path));
        }
        assertEquals(s.get("f").field("k"), s.get("f").field("k"));
    }

    @Test
    void aRowFarPastTheEndOfItsListIsValidatedOnItsOwn() {
        Schemas s = Schemas.create(instance("{\"f\":{\"hash\":\"a\",\"type\":\"object\",\"properties\":{\"items\":{\"type\":\"array\","
            + "\"items\":{\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\",\"minLength\":2}}}}}}}"));
        SchemaHandle view = s.get("f").withInput(map("items", new ArrayList<>(List.of(map("name", "Ada")))));
        long start = System.nanoTime();
        ValidationResult result = view.field("items.999999999.name").validate("A");
        assertEquals(List.of("minLength"), result.getIssues().stream().map(SchemaIssue::getCode).collect(java.util.stream.Collectors.toList()));
        assertTrue(view.field("items.999999999.name").validate("Ada").isValid());
        assertTrue(System.nanoTime() - start < 2_000_000_000L);
    }

    @Test
    void aDatafileSetAgainWithTheSameRevisionIsANewDatafile() {
        // The form's own entry is the same object, and only the schema it references changes.
        Featurevisor f = instance("{\"f\":{\"hash\":\"a\",\"type\":\"object\",\"properties\":{\"name\":{\"schema\":\"g\"}}},"
            + "\"g\":{\"hash\":\"b\",\"type\":\"string\"}}");
        Schemas s = Schemas.create(f);
        SchemaHandle handle = s.get("f");
        assertEquals(null, handle.field("name").getConstraints().getMaxLength());
        f.setDatafile(datafile("{\"g\":{\"hash\":\"c\",\"type\":\"string\",\"maxLength\":5}}"));
        assertEquals(Integer.valueOf(5), handle.field("name").getConstraints().getMaxLength());
    }

    @Test
    void factsOfAnOldEntryAreNeverServed() throws Exception {
        Featurevisor f = instance("{\"f\":{\"hash\":\"a\",\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"}}}}");
        Schemas s = Schemas.create(f);
        Field storeField = Schemas.class.getDeclaredField("store");
        storeField.setAccessible(true);
        Store store = (Store) storeField.get(s);
        Store.Facts old = store.facts("f");
        assertFalse(old.readsInput());
        f.setDatafile(datafile("{\"f\":{\"hash\":\"b\",\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\",\"trim\":true}}}}"), true);
        // A thread that read the old entry puts its facts in after the datafile cleared them.
        Field facts = Store.class.getDeclaredField("facts");
        facts.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, Store.Facts> kept = (Map<String, Store.Facts>) facts.get(store);
        kept.put("f", old);
        assertTrue(store.facts("f").readsInput());
        assertEquals(map("name", "Ada"), s.get("f").parse(map("name", " Ada ")));
    }

    @Test
    void aTranslatorThatThrowsFailsTheFutureOfAHandleWhoseChecksCanWait() throws Exception {
        Schemas s = Schemas.create(instance("{\"f\":{\"hash\":\"a\",\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"}},\"required\":[\"name\"]}}"),
            new SchemasOptions().translator((issue, info) -> { throw new IllegalStateException("no translation"); }));
        HandleOptions options = new HandleOptions().refine(Refinement.async("taken", "name", (value, info) -> CompletableFuture.completedFuture(true)));
        SchemaHandle handle = s.get("f", options);
        CompletableFuture<ValidationResult> future = handle.validateAsync(map());
        ExecutionException failed = org.junit.jupiter.api.Assertions.assertThrows(ExecutionException.class, future::get);
        assertEquals("no translation", failed.getCause().getMessage());
    }

    @Test
    void whetherABranchThroughAReferenceIsAConstantIsWhatTheReferencedSchemaSaysNow() {
        Featurevisor f = instance("{\"choice\":{\"hash\":\"a\",\"oneOf\":[{\"schema\":\"letter\"}]},\"letter\":{\"hash\":\"b\",\"const\":\"a\"}}");
        Schemas s = Schemas.create(f);
        assertFalse(s.get("choice").validate("b").isValid());
        f.setDatafile(datafile("{\"letter\":{\"hash\":\"c\",\"type\":\"string\"}}"));
        assertTrue(s.get("choice").validate("b").isValid());
    }
}

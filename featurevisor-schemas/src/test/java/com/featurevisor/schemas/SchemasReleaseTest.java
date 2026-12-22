package com.featurevisor.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.featurevisor.sdk.Featurevisor;
import com.featurevisor.sdk.FeaturevisorDiagnostic;
import com.featurevisor.sdk.FeaturevisorLogLevel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

/** Behaviour added before the release: references, diagnostics, handles and views. */
class SchemasReleaseTest {
    private final List<FeaturevisorDiagnostic> diagnostics = Collections.synchronizedList(new ArrayList<>());

    private static String datafile(String revision, String schemas) {
        return "{\"schemaVersion\":\"4\",\"revision\":\"" + revision + "\",\"segments\":{},\"features\":{},\"variables\":{},\"schemas\":" + schemas + "}";
    }

    private Featurevisor instance(String schemas) {
        return Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile("1", schemas))
            .logLevel(FeaturevisorLogLevel.WARN)
            .onDiagnostic(diagnostics::add));
    }

    private long count(String code) {
        synchronized (diagnostics) {
            return diagnostics.stream().filter(diagnostic -> code.equals(diagnostic.getCode())).count();
        }
    }

    private FeaturevisorDiagnostic first(String code) {
        synchronized (diagnostics) {
            return diagnostics.stream().filter(diagnostic -> code.equals(diagnostic.getCode())).findFirst().orElse(null);
        }
    }

    private static List<String> codes(SchemaResult result) {
        List<String> codes = new ArrayList<>();
        for (SchemaIssue issue : result.getIssues()) codes.add(issue.getCode());
        return codes;
    }

    @Test
    void choicesFromTwoBranchesNamingOneSchemaAndAListOfListsDoNotStopEarlyOrLoop() {
        Schemas s = Schemas.create(instance("{"
            + "\"size\":{\"hash\":\"a\",\"enum\":[\"s\",\"m\"]},"
            + "\"pick\":{\"hash\":\"b\",\"oneOf\":[{\"schema\":\"size\"},{\"schema\":\"size\"}]},"
            + "\"list\":{\"hash\":\"c\",\"type\":\"array\",\"items\":{\"schema\":\"list\"}}}"));
        assertEquals(2, s.get("pick").getOptions().size());
        assertEquals(RenderAs.LIST, s.get("list").getRenderAs());
    }

    @Test
    void unknownTypesFailEveryValueAndAMissingFieldIsNoMissingSchema() {
        Schemas s = Schemas.create(instance("{\"weird\":{\"hash\":\"a\",\"type\":\"nothing\"},"
            + "\"form\":{\"hash\":\"b\",\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"string\"}}}}"));
        assertEquals(List.of("type"), codes(s.validate("weird", "x")));
        assertEquals(List.of("type"), codes(s.validate("weird", 1)));
        assertEquals(List.of("schemaNotFound"), codes(s.get("form").field("nope").validate("x")));
        assertEquals(0, count("schema_not_found"));
        s.validate("absent", "x");
        assertEquals(1, count("schema_not_found"));
    }

    @Test
    void theNestingLimitMessageAndItsDedupeResetWithTheRevision() {
        Featurevisor f = instance("{\"tree\":{\"hash\":\"a\",\"type\":\"object\",\"properties\":{\"child\":{\"schema\":\"tree\"},\"name\":{\"type\":\"string\"}}}}");
        Schemas s = Schemas.create(f);
        assertTrue(s.isValid("tree", nested(128)));
        assertEquals(0, count("schema_reference_depth"));
        assertEquals(List.of("refineError"), codes(s.validate("tree", nested(129))));
        s.validate("tree", nested(129));
        assertEquals(1, count("schema_reference_depth"));
        assertEquals("Schema \"tree\" fails the value closed, since its references nest more than 128 deep in the value, or come back to it at the same value.",
            first("schema_reference_depth").getMessage());
        f.setDatafile(datafile("2", "{\"tree\":{\"hash\":\"a\",\"type\":\"object\",\"properties\":{\"child\":{\"schema\":\"tree\"},\"name\":{\"type\":\"string\"}}}}"));
        s.validate("tree", nested(129));
        assertEquals(2, count("schema_reference_depth"));
    }

    private static Map<String, Object> nested(int children) {
        Map<String, Object> value = new LinkedHashMap<>();
        // The leaf holds a value, since an optional object left with none is not there.
        value.put("name", "leaf");
        for (int index = 0; index < children; index++) {
            Map<String, Object> parent = new LinkedHashMap<>();
            parent.put("child", value);
            value = parent;
        }
        return value;
    }

    @Test
    void aCheckThatThrowsOrRejectsFailsClosedAndSaysSoOncePerRevision() {
        Featurevisor f = instance("{\"form\":{\"hash\":\"a\",\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"},\"city\":{\"type\":\"string\"}}}}");
        Refinement throwing = Refinement.of("boom", "name", (value, info) -> { throw new IllegalStateException("down"); });
        Refinement rejecting = Refinement.async("later", "city", (value, info) -> CompletableFuture.failedFuture(new IllegalStateException("no")));
        SchemaHandle form = Schemas.create(f).get("form", new HandleOptions().refine(throwing, rejecting));
        Map<String, Object> value = Map.of("name", "a", "city", "b");
        assertEquals(List.of("refineError", "refineError"), codes(form.validate(value)));
        form.validate(value);
        assertEquals(2, count("schema_check_error"));
        FeaturevisorDiagnostic diagnostic = first("schema_check_error");
        assertEquals(FeaturevisorLogLevel.ERROR, diagnostic.getLevel());
        assertEquals("Check \"boom\" of schema \"form\" threw or rejected, so the value it checks fails closed.", diagnostic.getMessage());
        assertEquals(Map.of("schemaKey", "form", "check", "boom", "path", "name"), diagnostic.getDetails());
        assertTrue(diagnostic.getOriginalError() instanceof IllegalStateException);
        f.setDatafile(datafile("2", "{\"form\":{\"hash\":\"a\",\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"},\"city\":{\"type\":\"string\"}}}}"));
        form.validate(value);
        assertEquals(4, count("schema_check_error"));
    }

    @Test
    void aCancelledValidationReportsNoCheckError() {
        Featurevisor f = instance("{\"form\":{\"hash\":\"a\",\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"}}}}");
        CompletableFuture<Boolean> answer = new CompletableFuture<>();
        Refinement slow = Refinement.async("slow", "name", (value, info) -> answer);
        SchemaHandle form = Schemas.create(f).get("form", new HandleOptions().refine(slow));
        CompletableFuture<SchemaResult> result = form.validateAsync(Map.of("name", "a"));
        result.cancel(true);
        answer.completeExceptionally(new IllegalStateException("late"));
        assertEquals(0, count("schema_check_error"));
    }

    @Test
    void theTranslatorRunsLastAndSeesTheMutation() {
        Featurevisor f = instance("{\"form\":{\"hash\":\"a\",\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"}},"
            + "\"mutations\":[{\"key\":\"strict\",\"conditions\":[{\"attribute\":\"country\",\"operator\":\"equals\",\"value\":\"nl\"}],\"operations\":[{\"op\":\"set\",\"path\":[\"properties\",\"name\",\"minLength\"],\"value\":5}]}]}}");
        List<String> seen = new ArrayList<>();
        Schemas s = Schemas.create(f, new SchemasOptions().translate((issue, info) -> {
            seen.add(issue.getCode() + ":" + issue.getMutation());
            return null;
        }));
        assertEquals(List.of("minLength"), codes(s.validate("form", Map.of("name", "ab"), Map.of("country", "nl"))));
        assertEquals(List.of("minLength:strict"), seen);
    }

    @Test
    void sameOptionsGiveTheSameHandleAndMissingKeysKeepNone() {
        Schemas s = Schemas.create(instance("{\"form\":{\"hash\":\"a\",\"type\":\"object\"}}"));
        HandleOptions options = new HandleOptions();
        assertSame(s.get("form", options), s.get("form", options));
        assertNotSame(s.get("form", options), s.get("form", new HandleOptions()));
        assertNotSame(s.get("form", options), s.get("form"));
        assertNotSame(s.get("nope"), s.get("nope"));
        assertNotSame(s.get("nope", options), s.get("nope", options));
        assertNull(s.get("form").field("a").getRenderAs());
    }

    @Test
    void aViewFollowsTheContext() {
        Featurevisor f = instance("{\"form\":{\"hash\":\"a\",\"type\":\"object\",\"properties\":{\"tax\":{\"type\":\"string\"}},\"required\":[],"
            + "\"mutations\":[{\"key\":\"dutch\",\"conditions\":[{\"attribute\":\"country\",\"operator\":\"equals\",\"value\":\"nl\"}],"
            + "\"operations\":[{\"op\":\"appendUnique\",\"path\":[\"required\"],\"value\":\"tax\"}]}]}}");
        SchemaHandle view = Schemas.create(f).get("form").withInput(new HashMap<>());
        assertFalse(view.field("tax").getConstraints().isRequired());
        f.setContext(Map.of("country", "nl"));
        assertTrue(view.field("tax").getConstraints().isRequired());
        f.setContext(Map.of("country", "de"));
        assertFalse(view.field("tax").getConstraints().isRequired());
    }

    @Test
    void thePatternCacheIsBounded() {
        for (int index = 0; index < Patterns.MAX_CACHED + 500; index++) Patterns.compile("^a" + index + "$");
        for (int index = 0; index < 100; index++) Patterns.compile("(" + index);
        assertTrue(Patterns.cached() <= Patterns.MAX_CACHED);
    }
}

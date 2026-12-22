package com.featurevisor.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.featurevisor.sdk.Featurevisor;
import com.featurevisor.sdk.FeaturevisorLogLevel;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** What the first round of the tutorial loop changed that the shared fixtures do not pin: checks, reads and versions. */
class SchemasRoundOneTest {
    private static Featurevisor instance(String schemas, Map<String, Object> context) {
        return Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString("{\"schemaVersion\":\"4\",\"revision\":\"1\",\"segments\":{},\"features\":{},\"variables\":{},\"schemas\":" + schemas + "}")
            .context(context).logLevel(FeaturevisorLogLevel.FATAL));
    }

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) map.put((String) pairs[index], pairs[index + 1]);
        return map;
    }

    private static final String FORM = "{\"form\":{\"hash\":\"f1\",\"type\":\"object\","
        + "\"properties\":{\"slug\":{\"type\":\"string\",\"annotations\":{\"title\":\"Slug\"}},\"orderNumber\":{\"type\":\"string\"},"
        + "\"items\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}}}}";

    @Test
    void aCheckGivesParamsThatFillItsMessageAndNeverOverwriteRefineOrTitle() {
        Schemas s = Schemas.create(instance(FORM, Map.of()));
        HandleOptions options = new HandleOptions().refine(Refinement.withParams("free", "slug",
            (value, info) -> CheckResult.fail(map("taken", value, "refine", "other", "title", "Other")))
            .message("{taken} is taken, said {refine} for {title}"));
        SchemaResult result = s.get("form", options).validate(map("slug", "ada"));
        SchemaIssue issue = result.getIssues().get(0);
        assertEquals("ada is taken, said free for Slug", issue.getMessage());
        assertEquals(List.of("taken", "refine", "title"), new ArrayList<>(issue.getParams().keySet()));
        assertEquals("free", issue.getParams().get("refine"));
        assertEquals("Slug", issue.getParams().get("title"));
        assertEquals("ada", issue.getParams().get("taken"));
    }

    @Test
    void checksOnOnePlaceRunInOrderAndStopAtTheFirstThatFails() {
        Schemas s = Schemas.create(instance(FORM, Map.of()));
        AtomicInteger asked = new AtomicInteger();
        HandleOptions options = new HandleOptions().refine(
            Refinement.of("checksum", "slug", (value, info) -> false),
            Refinement.async("account", "slug", (value, info) -> {
                asked.incrementAndGet();
                return CompletableFuture.completedFuture(true);
            }));
        SchemaResult result = s.get("form", options).validate(map("slug", "ada"));
        assertEquals(List.of("refine"), result.getIssues().stream().map(SchemaIssue::getCode).collect(java.util.stream.Collectors.toList()));
        assertEquals(0, asked.get());
        // Passing the first, the second is asked.
        HandleOptions passing = new HandleOptions().refine(
            Refinement.async("slow", "slug", (value, info) -> CompletableFuture.supplyAsync(() -> true)),
            Refinement.async("account", "slug", (value, info) -> {
                asked.incrementAndGet();
                return CompletableFuture.completedFuture(false);
            }));
        assertFalse(s.get("form", passing).validate(map("slug", "ada")).isValid());
        assertEquals(1, asked.get());
    }

    @Test
    void readsAndDependentsIncludeWhatChecksSay() {
        Schemas s = Schemas.create(instance(FORM, Map.of()));
        SchemaHandle handle = s.get("form", new HandleOptions().refine(
            Refinement.of("hasAdmin", "items", (value, info) -> true).reads("orderNumber")));
        assertTrue(handle.getReads().contains("orderNumber"));
        assertEquals(List.of("items"), handle.getDependents("orderNumber"));
        assertFalse(s.get("form").getReads().contains("orderNumber"));
    }

    @Test
    void aVersionFollowsWhatTheSchemaReadsAndHoldsNoContext() {
        String schemas = "{\"form\":{\"hash\":\"f1\",\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\",\"maxLength\":10}},"
            + "\"mutations\":[{\"key\":\"paid\",\"conditions\":[{\"attribute\":\"plan\",\"operator\":\"equals\",\"value\":\"paid\"}],"
            + "\"operations\":[{\"op\":\"set\",\"path\":[\"properties\",\"name\",\"maxLength\"],\"value\":80}]}]}}";
        Featurevisor f = instance(schemas, Map.of("plan", "free", "email", "user-1@example.com"));
        SchemaHandle handle = Schemas.create(f).get("form");
        String before = handle.getVersion();
        assertTrue(before.startsWith("f1 "));
        assertFalse(before.contains("free") || before.contains("user-1"));
        // A change to what nothing reads changes nothing.
        f.setContext(Map.of("plan", "free", "email", "user-2@example.com"));
        assertEquals(before, handle.getVersion());
        f.setContext(Map.of("plan", "paid", "email", "user-2@example.com"));
        assertNotEquals(before, handle.getVersion());
        assertFalse(handle.getVersion().contains("paid"));
    }

    @Test
    void aChecksIssueHasTheTitleOfAFieldAMutationAdds() {
        String schemas = "{\"form\":{\"hash\":\"f1\",\"type\":\"object\",\"properties\":{\"kind\":{\"type\":\"string\"}},"
            + "\"mutations\":[{\"key\":\"extra\",\"conditions\":[{\"input\":\"kind\",\"operator\":\"equals\",\"value\":\"x\"}],"
            + "\"operations\":[{\"op\":\"set\",\"path\":[\"properties\",\"nick\"],\"value\":{\"type\":\"string\",\"annotations\":{\"title\":\"Nickname\"}}}]}]}}";
        Schemas s = Schemas.create(instance(schemas, Map.of()));
        SchemaHandle handle = s.get("form", new HandleOptions().refine(Refinement.of("free", "nick", (value, info) -> false)));
        SchemaIssue issue = handle.validate(map("kind", "x", "nick", "ada")).getIssues().get(0);
        assertEquals("Nickname", issue.getParams().get("title"));
    }

    @Test
    void aSpecListsTheFieldsAViewLeavesOut() {
        String schemas = "{\"form\":{\"hash\":\"f1\",\"type\":\"object\",\"properties\":{"
            + "\"a\":{\"type\":\"string\",\"excluded\":true},"
            + "\"b\":{\"type\":\"object\",\"properties\":{\"c\":{\"type\":\"string\",\"excluded\":true},\"d\":{\"type\":\"string\"}}},"
            + "\"rows\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"x\":{\"type\":\"string\",\"excluded\":true}}}}}}}";
        Featurevisor f = instance(schemas, Map.of());
        List<List<Object>> found = new CliSchemaSpecValidator().excluded(f, "form",
            map("b", map("d", "1"), "rows", List.of(map("x", "1"), map())));
        assertEquals(List.of(List.of("a"), List.of("b", "c"), List.of("rows", 0, "x"), List.of("rows", 1, "x")), found);
        assertTrue(new CliSchemaSpecValidator().excluded(f, "form", map()).contains(List.of("a")));
    }
}

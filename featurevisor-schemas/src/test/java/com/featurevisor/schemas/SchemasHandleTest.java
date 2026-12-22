package com.featurevisor.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.featurevisor.sdk.Featurevisor;
import com.featurevisor.sdk.FeaturevisorLogLevel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** What the shared fixtures cannot hold of a handle: when its checks run, rows as dependents, subscribers and row indexes. */
class SchemasHandleTest {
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

    /** A VAT number only business accounts are offered, as a mutation adds it. */
    private static final String INVOICE = "{\"invoice\":{\"hash\":\"i1\",\"type\":\"object\","
        + "\"properties\":{\"method\":{\"type\":\"string\"}},"
        + "\"mutations\":[{\"key\":\"business\",\"conditions\":[{\"attribute\":\"plan\",\"operator\":\"equals\",\"value\":\"business\"}],"
        + "\"operations\":[{\"op\":\"set\",\"path\":[\"properties\",\"vat\"],\"value\":{\"type\":\"string\"}}]}]}}";

    @Test
    void aCheckRunsOnlyForAFieldTheValuesRulesHaveNow() {
        Schemas s = Schemas.create(instance(INVOICE, Map.of()));
        AtomicInteger asked = new AtomicInteger();
        SchemaHandle handle = s.get("invoice", new HandleOptions().refine(Refinement.of("registered", "vat", (value, info) -> {
            asked.incrementAndGet();
            return false;
        })));
        Map<String, Object> value = map("method", "card", "vat", "NL123");
        assertTrue(handle.validate(value, map("plan", "guest")).getIssues().stream().noneMatch(issue -> issue.getCode().equals("refine")));
        assertEquals(0, asked.get());
        assertFalse(handle.validate(value, map("plan", "business")).isValid());
        assertEquals(1, asked.get());
    }

    private static final String INVITES = "{\"invites\":{\"hash\":\"v1\",\"type\":\"object\",\"properties\":{"
        + "\"slug\":{\"type\":\"string\"},"
        + "\"invites\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"email\":{\"type\":\"string\"}}}}}}}";

    @Test
    void aFieldACheckReadsAcrossRowsHasTheOtherRowsAmongItsDependents() {
        Schemas s = Schemas.create(instance(INVITES, Map.of()));
        SchemaHandle handle = s.get("invites", new HandleOptions().refine(
            Refinement.of("unique", "invites[].email", (value, info) -> true).reads("invites[].email"),
            Refinement.of("alone", "slug", (value, info) -> true).reads("slug")));
        assertEquals(List.of("invites[].email"), handle.getDependents("invites.1.email"));
        // A check on one field reading only itself lists nothing.
        assertEquals(List.of(), handle.getDependents("slug"));
    }

    @Test
    void paramsThatAreNotJsonValuesFailTheCheckClosed() {
        Schemas s = Schemas.create(instance(INVITES, Map.of()));
        SchemaHandle handle = s.get("invites", new HandleOptions().refine(
            Refinement.withParams("dated", "slug", (value, info) -> CheckResult.fail(map("since", new java.util.Date()))),
            Refinement.withParams("fine", "invites[].email", (value, info) -> CheckResult.fail(map("list", List.of(1, "a", map("x", true)))))));
        SchemaResult result = handle.validate(map("slug", "a", "invites", List.of(map("email", "b"))));
        Map<String, String> codes = new LinkedHashMap<>();
        for (SchemaIssue issue : result.getIssues()) codes.put(String.join(".", issue.getPath().stream().map(String::valueOf).toArray(String[]::new)), issue.getCode());
        assertEquals("refineError", codes.get("slug"));
        assertEquals("refine", codes.get("invites.0.email"));
        // Issues carry JSON values only, so the response can be written as it is.
        assertTrue(result.toString().length() > 0);
    }

    private static final String PLANS = "{\"form\":{\"hash\":\"f1\",\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\",\"maxLength\":10}},"
        + "\"mutations\":[{\"key\":\"paid\",\"conditions\":[{\"attribute\":\"plan\",\"operator\":\"equals\",\"value\":\"paid\"}],"
        + "\"operations\":[{\"op\":\"set\",\"path\":[\"properties\",\"name\",\"maxLength\"],\"value\":80}]}]}}";

    @Test
    void subscribeFollowsTheVersionAContextTheRulesReadIncluded() {
        Featurevisor f = instance(PLANS, map("plan", "free"));
        Schemas s = Schemas.create(f);
        SchemaHandle handle = s.get("form");
        AtomicInteger heard = new AtomicInteger();
        handle.subscribe(heard::incrementAndGet);
        f.setContext(map("plan", "paid"));
        assertEquals(1, heard.get());
        // A locale nothing reads changes no version, so nobody hears of it.
        f.setContext(map("locale", "nl"));
        assertEquals(1, heard.get());
        f.setContext(map("plan", "free"));
        assertEquals(2, heard.get());
    }

    @Test
    void fieldTakesAWholeNumberAsARowsIndex() {
        Schemas s = Schemas.create(instance(INVITES, Map.of()));
        SchemaHandle rows = s.get("invites").field("invites");
        assertEquals("invites.2", rows.field(2).getPath());
        assertEquals(rows.field("2"), rows.field(2));
        assertThrows(IllegalArgumentException.class, () -> rows.field(-1));
        assertThrows(IllegalArgumentException.class, () -> rows.field(1000000000));
    }

    @Test
    void anOpenObjectsValueIssueCarriesItsKeyAndAQuotedKeyIsAField() {
        String schemas = "{\"form\":{\"hash\":\"f1\",\"type\":\"object\",\"properties\":{\"labels\":{\"type\":\"object\","
            + "\"properties\":{\"member.joined\":{\"type\":\"string\"}},\"additionalProperties\":{\"type\":\"string\",\"minLength\":2}}}}}";
        Schemas s = Schemas.create(instance(schemas, Map.of()));
        SchemaHandle handle = s.get("form");
        SchemaResult result = handle.validate(map("labels", map("a", "x", "member.joined", 5)));
        SchemaIssue short1 = result.getIssues().stream().filter(issue -> issue.getCode().equals("minLength")).findFirst().get();
        assertEquals("a", short1.getParams().get("key"));
        SchemaHandle quoted = handle.field("labels[\"member.joined\"]");
        assertEquals("labels[\"member.joined\"]", quoted.getPath());
        assertEquals(quoted.getPath(), handle.field("labels").child("member.joined").getPath());
        assertEquals("labels[\"member.joined\"]", result.getIssues().stream().filter(issue -> issue.getCode().equals("type")).findFirst().get().getField());
        assertEquals(List.of("labels[\"member.joined\"]"), handle.field("labels").getFieldKeys().stream().map(key -> "labels[\"" + key + "\"]").collect(java.util.stream.Collectors.toList()));
    }

    private static final String PARCEL = "{\"parcel\":{\"hash\":\"p1\",\"type\":\"object\",\"properties\":{"
        + "\"note\":{\"type\":\"string\",\"blank\":\"absent\"},"
        + "\"code\":{\"type\":\"string\",\"excluded\":true},"
        + "\"box\":{\"type\":\"object\",\"properties\":{\"size\":{\"type\":\"string\"},\"colour\":{\"type\":\"string\"}}}},"
        + "\"issues\":[{\"key\":\"sized\",\"conditions\":[{\"input\":\"box.size\",\"operator\":\"notExists\"}],"
        + "\"path\":\"box.size\",\"message\":\"Give a size\",\"params\":{\"box\":{\"input\":\"box\"}}}]}}";

    @Test
    void aPassingFieldThatIsExcludedOrBlankAnswersNull() {
        SchemaHandle handle = Schemas.create(instance(PARCEL, Map.of())).get("parcel");
        for (SchemaResult result : List.of(handle.field("code").validate("A1"), handle.field("note").validate(""),
                handle.field("note").validate(SchemaHandle.ABSENT), handle.field("note").validateAsync("").join())) {
            assertTrue(result.isValid());
            assertNull(result.getValue());
        }
        assertNull(handle.field("note").parse(""));
    }

    @Test
    void aCheckAndASearchSeeNullRatherThanNoValue() {
        List<Object> seen = new ArrayList<>();
        SchemaHandle handle = Schemas.create(instance(PARCEL, Map.of())).get("parcel", new HandleOptions().optionSource(
            OptionSource.of("notes", "note").search((query, info) -> {
                seen.add(info.getInput());
                seen.add(info.read(""));
                return List.of();
            })));
        handle.withInput(SchemaHandle.ABSENT).field("note").search("a").join();
        assertEquals(Arrays.asList(null, null), seen);
    }

    @Test
    void aFieldValidatedWithoutAValueIsNotAKeyOfTheViewsInput() {
        SchemaHandle handle = Schemas.create(instance(PARCEL, Map.of())).get("parcel");
        List<SchemaIssue> issues = handle.withInput(map("box", map("colour", "red"))).field("box.size").validate(SchemaHandle.ABSENT).getIssues();
        assertEquals(1, issues.size());
        assertEquals(map("colour", "red"), issues.get(0).getParams().get("box"));
    }
}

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

    @Test
    void aKeyOfAnOpenObjectHasThatKeysDependentsAndAListedKeyItsOwn() {
        SchemaHandle handle = Schemas.create(instance("{\"page\":{\"hash\":\"p1\",\"type\":\"object\",\"properties\":{\"titles\":{\"type\":\"object\",\"properties\":{\"en\":{\"type\":\"string\"}},\"additionalProperties\":{\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\"},\"note\":{\"type\":\"string\"}},\"required\":[],\"mutations\":[{\"key\":\"noted\",\"conditions\":[{\"input\":\"text\",\"operator\":\"exists\"}],\"operations\":[{\"op\":\"set\",\"path\":[\"properties\",\"note\",\"minLength\"],\"value\":2}]}]}},\"rows\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"additionalProperties\":{\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\"},\"note\":{\"type\":\"string\"}},\"required\":[],\"mutations\":[{\"key\":\"noted\",\"conditions\":[{\"input\":\"text\",\"operator\":\"exists\"}],\"operations\":[{\"op\":\"set\",\"path\":[\"properties\",\"note\",\"minLength\"],\"value\":3}]}]}}}},\"required\":[\"titles\"]}}", Map.of())).get("page");
        assertEquals(List.of("titles.*.note"), handle.getDependents("titles.*.text"));
        assertEquals(List.of("titles.nl.note"), handle.getDependents("titles.nl.text"));
        assertEquals(List.of("titles[\"nl.be\"].note"), handle.getDependents("titles[\"nl.be\"].text"));
        assertEquals(List.of("rows.1.nl.note"), handle.getDependents("rows.1.nl.text"));
        assertEquals(List.of("nl.note"), handle.field("titles").getDependents("nl.text"));
        // `en` is a field of its own, which none of the others' rules are about.
        assertEquals(List.of(), handle.getDependents("titles.en.text"));
    }

    @Test
    void aFieldOfAnOptionalOpenObjectDecidesWhetherAKeyItRequiresIsAskedFor() {
        SchemaHandle handle = Schemas.create(instance("{\"page\":{\"hash\":\"p2\",\"type\":\"object\",\"properties\":{\"titles\":{\"type\":\"object\",\"properties\":{\"en\":{\"type\":\"string\"}},\"additionalProperties\":{\"type\":\"string\"},\"required\":[\"nl\"]}}}}", Map.of())).get("page");
        assertTrue(handle.validate(map()).isValid());
        assertEquals(1, handle.validate(map("titles", map("en", "Home"))).getIssues().size());
        assertEquals(List.of("titles.nl"), handle.getDependents("titles.en"));
        assertEquals(List.of("titles.en", "titles.nl"), handle.getDependents("titles.de"));
    }

    @Test
    void progressCountsInsideTheValuesOfAnOpenObjectInNameOrderAfterTheFieldsItLists() {
        Map<String, Object> value = map("nl", map("text", "Thuis"), "de", map(), "en", map(), "nl.be", map());
        SchemaProgress progress = Schemas.create(instance("{\"page\":{\"hash\":\"p1\",\"type\":\"object\",\"properties\":{\"labels\":{\"type\":\"object\",\"properties\":{\"nl\":{\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\"}},\"required\":[\"text\"]}}}}},\"titles\":{\"hash\":\"t1\",\"type\":\"object\",\"properties\":{\"en\":{\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\"}},\"required\":[\"text\"]}},\"additionalProperties\":{\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\"}},\"required\":[\"text\"]},\"required\":[\"en\",\"fr\"]}}", Map.of())).get("titles").withInput(value).getProgress();
        assertEquals(List.of("fr", "en.text", "de.text", "nl.text", "[\"nl.be\"].text"), progress.getRequired());
        assertEquals(List.of("fr", "en.text", "de.text", "[\"nl.be\"].text"), progress.getMissing());
    }

    @Test
    void progressCountsInsideASchemaThatHoldsItselfAtEveryDepthTheValueReaches() {
        Schemas s = Schemas.create(instance("{\"comment\":{\"hash\":\"c1\",\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\"},\"replies\":{\"type\":\"array\",\"items\":{\"schema\":\"comment\"}}},\"required\":[\"text\"]},\"chain\":{\"hash\":\"c2\",\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"},\"next\":{\"schema\":\"chain\"}},\"required\":[\"name\",\"next\"]}}", Map.of()));
        Map<String, Object> value = map("text", "Hello",
            "replies", List.of(map("replies", List.of(map("text", "Hi", "replies", List.of(map()))))));
        assertEquals(List.of("replies.0.text", "replies.0.replies.0.replies.0.text"),
            s.get("comment").withInput(value).getProgress().getMissing());
        // One that always requires itself has no end, so what nothing was entered for is not followed.
        assertEquals(List.of("name"), s.get("chain").withInput(map("next", map("name", "b"))).getProgress().getMissing());
    }

    @Test
    void aCheckWordsAnItemByItsListsTitleHoweverDeepListsNestAndWhateverSetIt() {
        SchemaHandle handle = Schemas.create(instance("{\"form\":{\"hash\":\"f1\",\"type\":\"object\",\"properties\":{\"grid\":{\"type\":\"array\",\"annotations\":{\"title\":\"Grid\"},\"items\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}},\"tags\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}},\"mutations\":[{\"key\":\"titled\",\"conditions\":\"*\",\"operations\":[{\"op\":\"set\",\"path\":[\"properties\",\"tags\",\"annotations\"],\"value\":{\"title\":\"Tags\"}}]}]}}", Map.of()))
            .get("form", new HandleOptions().refine(refused("grid[][]"), refused("tags[]")));
        Map<String, Object> value = map("grid", List.of(List.of("a")), "tags", List.of("a"));
        assertEquals(List.of("Grid is refused", "Tags is refused"), messages(handle.validate(value)));
        SchemaHandle view = handle.withInput(value);
        assertEquals(List.of("Grid is refused"), messages(view.field("grid.0.0").validate("a")));
        assertEquals(List.of("Tags is refused"), messages(view.field("tags.0").validate("a")));
    }

    @Test
    void rulesEntriesAndChecksNameAListsItemAndAnOpenObjectsValueAlike() {
        SchemaHandle handle = Schemas.create(instance("{\"form\":{\"hash\":\"f2\",\"type\":\"object\",\"properties\":{\"rows\":{\"type\":\"array\",\"annotations\":{\"title\":\"Rows\"},\"items\":{\"type\":\"object\",\"properties\":{\"by\":{\"type\":\"string\"}},\"issues\":[{\"key\":\"entry\",\"conditions\":[{\"input\":\"by\",\"operator\":\"equals\",\"value\":\"entry\"}],\"message\":\"{title}, entry\"}]}},\"labels\":{\"type\":\"object\",\"additionalProperties\":{\"type\":\"object\",\"properties\":{\"by\":{\"type\":\"string\"}},\"issues\":[{\"key\":\"entry\",\"conditions\":[{\"input\":\"by\",\"operator\":\"equals\",\"value\":\"entry\"}],\"message\":\"{key}, entry\"}]}}}}}", Map.of())).get("form", new HandleOptions()
            .refine(Refinement.of("row", "rows[]", (value, info) -> false).message("{title}, check"),
                Refinement.of("label", "labels.*", (value, info) -> false).message("{key}, check"))
            .messages(Map.of("rows[]", Map.of("type", "{title}, rule"), "labels.*", Map.of("type", "{key}, rule"))));
        // An issue at a place holds back the checks of it, so each place has one.
        Map<String, Object> value = map("rows", List.of(1, map("by", "entry"), map()),
            "labels", map("nl", 1, "a.b", map("by", "entry"), "de", map()));
        assertEquals(List.of("Rows, rule", "Rows, entry", "nl, rule", "a.b, entry", "Rows, check", "de, check"),
            messages(handle.validate(value)));
    }

    @Test
    void aFieldValidatedAloneInsideAnOptionalObjectThatIsEmptyOrAbsentIsNotRequired() {
        SchemaHandle handle = Schemas.create(instance("{\"a\":{\"hash\":\"a1\",\"type\":\"object\",\"properties\":{\"address\":{\"type\":\"object\",\"properties\":{\"city\":{\"type\":\"string\"}},\"required\":[\"city\"]}}}}", Map.of())).get("a");
        for (Map<String, Object> input : List.of(map(), map("address", map()))) {
            SchemaHandle field = handle.withInput(input).field("address.city");
            assertEquals(List.of(), field.validate(SchemaHandle.ABSENT).getIssues(), input.toString());
        }
    }

    @Test
    void progressDoesNotCallARequiredKeyOfAnOpenObjectMissingWhenItHoldsAnEmptyObject() {
        Schemas s = Schemas.create(instance("{\"any\":{\"hash\":\"o1\",\"type\":\"object\",\"additionalProperties\":true,\"required\":[\"fr\"]},\"objects\":{\"hash\":\"o2\",\"type\":\"object\",\"additionalProperties\":{\"type\":\"object\",\"properties\":{\"t\":{\"type\":\"string\"}}},\"required\":[\"fr\"]},\"nested\":{\"hash\":\"o3\",\"type\":\"object\",\"properties\":{\"l\":{\"type\":\"object\",\"required\":[\"fr\"]}},\"required\":[\"l\"]}}", Map.of()));
        for (String key : List.of("any", "objects")) {
            SchemaProgress progress = s.get(key).withInput(map("fr", map())).getProgress();
            assertEquals(List.of("fr"), progress.getRequired(), key);
            assertEquals(List.of(), progress.getMissing(), key);
        }
        assertEquals(List.of(), s.get("nested").withInput(map("l", map("fr", map()))).getProgress().getMissing());
    }

    @Test
    void variantsCanBeToldApartBySchemasThatHoldTheirConstants() {
        SchemaHandle handle = Schemas.create(instance("{\"order\":{\"type\":\"object\",\"properties\":{\"pay\":{\"oneOf\":[{\"type\":\"object\",\"properties\":{\"method\":{\"schema\":\"card\",\"messages\":{\"enum\":\"Pay by card or bank.\"}},\"token\":{\"type\":\"string\"}},\"required\":[\"method\",\"token\"]},{\"type\":\"object\",\"properties\":{\"method\":{\"schema\":\"bank\"},\"iban\":{\"type\":\"string\"}},\"required\":[\"method\",\"iban\"]}]}},\"hash\":\"o1\"},\"card\":{\"hash\":\"k1\",\"type\":\"string\",\"const\":\"card\"},\"bank\":{\"hash\":\"k2\",\"type\":\"string\",\"const\":\"bank\",\"messages\":{\"required\":\"Choose.\"}}}", Map.of())).get("order");
        assertEquals(List.of(), messages(handle.validate(map("pay", map("method", "card", "token", "t")))));
        assertEquals(List.of(), messages(handle.validate(map("pay", map("method", "bank", "iban", "i")))));
        assertEquals(List.of("Value at \"pay.iban\" is required."), messages(handle.validate(map("pay", map("method", "bank")))));
        assertEquals(List.of("Pay by card or bank."), messages(handle.validate(map("pay", map("method", "cash")))));
        List<Object> offered = new ArrayList<>();
        for (SchemaOption option : handle.field("pay.method").getOptions()) offered.add(option.getValue());
        assertEquals(List.of("card", "bank"), offered);
    }

    @Test
    void aGroupNobodyFilledInAsksForNoOtherAndOneThatIsAskedForDoes() {
        SchemaHandle handle = Schemas.create(instance("{\"form\":{\"hash\":\"g1\",\"type\":\"object\",\"properties\":{\"code\":{\"type\":\"string\",\"blank\":\"absent\"},\"billing\":{\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"}},\"required\":[\"name\"]},\"shipping\":{\"type\":\"object\",\"properties\":{\"street\":{\"type\":\"string\"}},\"required\":[\"street\"]},\"contact\":{\"type\":\"object\",\"properties\":{\"phone\":{\"type\":\"string\"}},\"required\":[\"phone\"]}},\"dependentRequired\":{\"code\":[\"shipping\"],\"billing\":[\"shipping\"],\"shipping\":[\"contact\"]}}}", Map.of())).get("form");
        Map<String, Object> untouched = map("billing", map(), "shipping", map(), "contact", map());
        for (Map<String, Object> value : List.of(untouched, map("billing", map(), "shipping", map(), "contact", map(), "code", " "))) {
            SchemaResult result = handle.validate(value);
            assertEquals(List.of(), result.getIssues());
            assertEquals(map(), result.getValue());
        }
        Map<String, Object> asked = map("billing", map("name", "Ada"), "shipping", map(), "contact", map());
        List<String> found = new ArrayList<>();
        for (SchemaIssue issue : handle.validate(asked).getIssues()) found.add(issue.getCode() + " " + issue.getField());
        assertEquals(List.of("required shipping.street", "required contact.phone"), found);
    }

    @Test
    void aKeyAddedToAnOpenObjectIsStillThereWhenTheFormOpensAgain() {
        SchemaHandle handle = Schemas.create(instance("{\"form\":{\"hash\":\"g2\",\"type\":\"object\",\"properties\":{\"cover\":{\"type\":\"object\",\"properties\":{\"title\":{\"type\":\"string\",\"blank\":\"absent\"}}},\"pages\":{\"type\":\"object\",\"additionalProperties\":{\"type\":\"object\",\"properties\":{\"title\":{\"type\":\"string\",\"blank\":\"absent\"}}}}}}}", Map.of())).get("form");
        Map<String, Object> pages = map("en", map("title", "Hello"), "nl", map("title", ""));
        assertEquals(map("pages", pages), handle.startingValues(map("cover", map("title", ""), "pages", pages)));
        assertEquals(map("pages", map("nl", map())), handle.startingValues(map("pages", map("nl", map()))));
    }

    private static Refinement refused(String path) {
        return Refinement.of(path, path, (value, info) -> false).message("{title} is refused");
    }

    private static List<String> messages(SchemaResult result) {
        List<String> messages = new ArrayList<>();
        for (SchemaIssue issue : result.getIssues()) messages.add(issue.getMessage());
        return messages;
    }
}

package com.featurevisor.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.featurevisor.sdk.EvaluateOptions;
import com.featurevisor.sdk.Featurevisor;
import com.featurevisor.sdk.FeaturevisorEventName;
import com.featurevisor.sdk.FeaturevisorLogLevel;
import com.featurevisor.sdk.FeaturevisorModule;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** What a request can make a validation do, what is kept between calls, and who hears of a change first. */
class SchemasLimitsTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) map.put((String) pairs[index], pairs[index + 1]);
        return map;
    }

    private static Map<String, Object> json(String text) {
        try {
            return JSON.readValue(text.replace('\'', '"'), new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {});
        } catch (Exception failed) {
            throw new IllegalArgumentException(failed);
        }
    }

    private static String datafile(Map<String, Object> schemas, String revision) {
        try {
            return JSON.writeValueAsString(map("schemaVersion", "4", "revision", revision, "segments", map(),
                "features", map("beta", map("key", "beta", "bucketBy", "userId",
                    "traffic", List.of(map("key", "all", "segments", "*", "percentage", 0, "allocation", List.of())))),
                "variables", map(), "schemas", schemas));
        } catch (Exception failed) {
            throw new IllegalStateException(failed);
        }
    }

    private static Featurevisor instance(Map<String, Object> schemas) {
        return Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile(schemas, "1")).logLevel(FeaturevisorLogLevel.FATAL));
    }

    private static Schemas schemas(Map<String, Object> schemas) {
        return Schemas.create(instance(schemas));
    }

    private static final String TREE = "{'hash':'t','type':'object','properties':{"
        + "'name':{'type':'string'},'children':{'type':'array','items':{'schema':'tree'}}}}";

    private static List<List<Object>> paths(SchemaResult result) {
        List<List<Object>> paths = new ArrayList<>();
        for (SchemaIssue issue : result.getIssues()) paths.add(issue.getPath());
        return paths;
    }

    private static List<String> codes(SchemaResult result) {
        List<String> codes = new ArrayList<>();
        for (SchemaIssue issue : result.getIssues()) codes.add(issue.getCode());
        return codes;
    }

    // The shared fixture

    private static JsonNode limits() throws Exception {
        return fixture().get("limits");
    }

    private static JsonNode fixture() throws Exception {
        try (InputStream stream = SchemasLimitsTest.class.getResourceAsStream("/conformance/schemas-datafile.json")) {
            return JSON.readTree(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static List<Object> plain(List<SchemaIssue> issues) {
        List<Object> found = new ArrayList<>();
        for (SchemaIssue issue : issues) {
            Map<String, Object> plain = map("message", issue.getMessage(), "path", issue.getPath(), "code", issue.getCode(),
                "params", issue.getParams(), "schema", issue.getSchema());
            if (issue.getMutation() != null) plain.put("mutation", issue.getMutation());
            found.add(plain);
        }
        return found;
    }

    private static Object value(JsonNode node) {
        return JSON.convertValue(node, Object.class);
    }

    @Test
    void answersTheSharedLimitsInTheTimeATestHas() throws Exception {
        JsonNode limits = limits();
        Schemas s = Schemas.create(Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(JSON.writeValueAsString(limits.get("datafile"))).logLevel(FeaturevisorLogLevel.FATAL)));
        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            for (JsonNode each : limits.get("values")) {
                Object value = value(each.get("value"));
                for (int level = 0; level < each.get("levels").asInt(); level++) value = map(each.get("under").asText(), value);
                SchemaResult result = s.validate(each.get("schema").asText(), value);
                assertEquals(Members.canonical(each.get("issues")), Members.canonical(plain(result.getIssues())), each.toString());
            }
            for (JsonNode each : limits.get("names")) {
                String name = each.get("repeat").asText().repeat(each.get("times").asInt()) + each.get("last").asText();
                Object read = s.get(each.get("schema").asText()).fromFormData(Collections.singletonMap(name, List.of("x")));
                int depth = 0;
                while (read instanceof Map && ((Map<?, ?>) read).containsKey(each.get("under").asText())) {
                    read = ((Map<?, ?>) read).get(each.get("under").asText());
                    depth++;
                }
                assertEquals(each.get("depth").asInt(), depth, "a name of " + each.get("times") + " steps");
            }
            for (JsonNode each : limits.get("fields")) {
                String path = each.get("repeat").asText().repeat(each.get("times").asInt()) + each.get("last").asText();
                SchemaHandle view = s.get(each.get("schema").asText()).withInput(value(each.get("input")));
                SchemaResult result = view.field(path).validate(value(each.get("value")));
                assertEquals(Members.canonical(each.get("issues")), Members.canonical(plain(result.getIssues())), "a field " + each.get("times") + " deep");
                if (each.has("dependents")) assertEquals(value(each.get("dependents")), view.getDependents(path));
            }
        });
    }

    @Test
    void aMergeThatKeepsItsRevisionReachesAHandleKeptFromBefore() throws Exception {
        JsonNode merged = fixture().get("keptRevisionMerged");
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(JSON.writeValueAsString(merged.get("first"))).logLevel(FeaturevisorLogLevel.FATAL));
        SchemaHandle handle = Schemas.create(f).get(merged.get("schema").asText());
        answersAs(merged, "before", handle);
        f.setDatafile(JSON.writeValueAsString(merged.get("merge")));
        answersAs(merged, "after", handle);
    }

    private static void answersAs(JsonNode merged, String when, SchemaHandle handle) {
        JsonNode expected = merged.get(when);
        expected.get("constraints").fields().forEachRemaining(field -> assertEquals(
            Members.canonical(value(field.getValue())), Members.canonical(set(handle.field(field.getKey()).getConstraints())), when));
        for (int index = 0; index < merged.get("values").size(); index++) {
            SchemaResult result = handle.validate(value(merged.get("values").get(index)));
            JsonNode answer = expected.get("results").get(index);
            assertEquals(Members.canonical(answer.get("issues")), Members.canonical(plain(result.getIssues())), when);
            if (result.getIssues().isEmpty()) {
                assertEquals(Members.canonical(value(answer.get("value"))), Members.canonical(result.getValue()), when);
            }
        }
    }

    /** The limits a field has, as the fixture writes them. */
    private static Map<String, Object> set(FieldConstraints constraints) {
        Map<String, Object> found = new LinkedHashMap<>();
        if (constraints.isRequired()) found.put("required", true);
        if (constraints.getMinLength() != null) found.put("minLength", constraints.getMinLength());
        if (constraints.getMaxLength() != null) found.put("maxLength", constraints.getMaxLength());
        return found;
    }

    // What a request can make a validation do

    private static Object nest(int levels, Object inner) {
        Object value = inner;
        for (int level = 0; level < levels; level++) value = map("not", value, "a", "x");
        return value;
    }

    @Test
    void branchesThatLeadToTheSameSchemaTryEachValueOnce() {
        Schemas s = schemas(map("rule", json("{'hash':'r','oneOf':["
            + "{'type':'object','properties':{'not':{'schema':'rule'},'a':{'type':'string'}}},"
            + "{'type':'object','properties':{'not':{'schema':'rule'},'b':{'type':'string','trim':true}},'required':['b']}]}")));
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            assertTrue(s.validate("rule", nest(40, map("a", "x"))).isValid());
            assertEquals(nest(40, map("b", "y")), s.validate("rule", nest(40, map("b", " y "))).getValue());
            assertEquals(List.of("oneOf"), codes(s.validate("rule", nest(40, map("c", 1)))));
        });
    }

    /** Whether the branch reads what is beside its value itself, through its items, or through a schema it references. */
    @Test
    void aBranchTriedAgainBesideAnotherValueReadsWhatIsBesideItThere() {
        String limit = "{'lookup':{'table':{'small':1,'large':2}},'key':{'input':'size'}}";
        List<String> branches = List.of(
            "{'type':'array','items':{'type':'string'},'maxItems':" + limit + "}",
            "{'type':'array','items':{'type':'string','maxLength':" + limit + "}}",
            "{'schema':'limited'}");
        for (String branch : branches) {
            String rows = "{'type':'array','items':{'type':'object','properties':{'size':{'type':'string'},"
                + "'tags':{'oneOf':[" + branch + ",{'type':'array','items':{'type':'string'},'minItems':9}]}}}}";
            Schemas s = schemas(map(
                "limited", json("{'hash':'l','type':'array','items':{'type':'string','maxLength':" + limit + "}}"),
                // Inside a branch being tried, where what a branch said of a value is remembered.
                "rows", json("{'hash':'r','oneOf':[" + rows + ",{'type':'array','minItems':9,'items':{'type':'string'}}]}")));
            // One list held by two rows, as a value built in code can hold it.
            List<Object> shared = List.of("ab", "cd");
            assertEquals(List.of("oneOf"), codes(s.validate("rows", List.of(map("size", "large", "tags", shared), map("size", "small", "tags", shared)))), branch);
            assertTrue(s.validate("rows", List.of(map("size", "large", "tags", shared), map("size", "large", "tags", shared))).isValid(), branch);
        }
    }

    @Test
    void aCheckInCodeBesideManyFailingRowsLooksAtEachIssueOnce() {
        Schemas s = schemas(map("team", json("{'hash':'t','type':'object','properties':{'rows':{'type':'array','items':"
            + "{'type':'object','properties':{'email':{'type':'string','minLength':3}}}}}}")));
        for (List<String> reads : List.of(List.<String>of(), List.of("rows[].other"))) {
            List<Object> asked = Collections.synchronizedList(new ArrayList<>());
            SchemaHandle team = s.get("team", new HandleOptions().refine(
                Refinement.of("free", "rows[].email", (email, info) -> asked.add(email)).reads(reads.toArray(new String[0]))));
            List<Object> rows = new ArrayList<>();
            for (int at = 0; at < 20_000; at++) rows.add(map("email", at % 2 == 1 ? "user" : "x"));
            // Comparing each row with every issue took minutes.
            assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
                assertEquals(10_000, team.validate(map("rows", rows)).getIssues().size());
                assertEquals(10_000, asked.size());
            });
        }
    }

    private static Map<String, Object> combinations() {
        List<Object> mutations = new ArrayList<>();
        Map<String, Object> properties = map();
        for (int at = 0; at < 10; at++) {
            properties.put("f" + at, map("type", "boolean"));
            properties.put("f" + at + "Why", map("type", "string"));
            mutations.add(map("key", "f" + at, "conditions", map("input", "f" + at, "operator", "equals", "value", true),
                "operations", List.of(map("op", "append", "path", List.of("required"), "value", "f" + at + "Why"))));
        }
        return map("hash", "f", "type", "object", "properties", properties, "required", List.of(), "mutations", mutations);
    }

    @Test
    void aNodeKeepsABoundedNumberOfCombinationsOfItsMutations() throws Exception {
        Store store = new Store(instance(map("form", combinations())));
        Schemas s = schemas(map("form", combinations()));
        for (int round = 0; round < 2; round++) {
            for (int bits = 0; bits < 1024; bits++) {
                Map<String, Object> value = map();
                List<List<Object>> expected = new ArrayList<>();
                for (int at = 0; at < 10; at++) {
                    if ((bits & (1 << at)) == 0) continue;
                    value.put("f" + at, true);
                    expected.add(List.of("f" + at + "Why"));
                }
                assertEquals(expected, paths(s.validate("form", value)));
            }
        }
        Map<String, Object> node = store.entry("form");
        Map<String, Object> first = Engine.mutatedRules(node, "0,", store);
        assertSame(first, Engine.mutatedRules(node, "0,", store));
        for (int bits = 0; bits < 256; bits++) {
            StringBuilder id = new StringBuilder();
            for (int at = 0; at < 9; at++) if ((bits & (1 << at)) != 0) id.append(at).append(',');
            Engine.mutatedRules(node, id.append("9,").toString(), store);
        }
        assertNotSame(first, Engine.mutatedRules(node, "0,", store));
        assertEquals(first, Engine.mutatedRules(node, "0,", store));
        store.close();
    }

    @Test
    void theFieldsACombinationMakesGoWithIt() throws Exception {
        Map<String, Object> properties = map();
        List<Object> mutations = new ArrayList<>();
        for (int at = 0; at < 10; at++) {
            properties.put("on" + at, map("type", "boolean"));
            properties.put("text" + at, map("type", "string"));
            mutations.add(map("key", "m" + at, "conditions", map("input", "on" + at, "operator", "equals", "value", true),
                "operations", List.of(map("op", "set", "path", List.of("properties", "text" + at, "maxLength"), "value", 3))));
        }
        Schemas s = schemas(map("form", map("hash", "f", "type", "object", "properties", properties, "mutations", mutations)));
        s.validate("form", map());
        java.lang.reflect.Field held = Schemas.class.getDeclaredField("store");
        held.setAccessible(true);
        java.lang.reflect.Field nodes = Store.class.getDeclaredField("nodes");
        nodes.setAccessible(true);
        Generations<?> kept = (Generations<?>) nodes.get(held.get(s));
        int before = kept.size();
        for (int bits = 0; bits < 1024; bits++) {
            Map<String, Object> value = map();
            for (int at = 0; at < 10; at++) if ((bits & (1 << at)) != 0) value.put("on" + at, true);
            s.validate("form", value);
        }
        assertEquals(before, kept.size());
    }

    @Test
    void whatIsKeptForNodesStartsAgainWhenFull() {
        Generations<Integer> kept = new Generations<>();
        for (int at = 0; at < 3 * Generations.MAX; at++) kept.putIfAbsent(new Identity(new Object()), at);
        assertTrue(kept.size() <= 2 * Generations.MAX);
    }

    @Test
    void aFormNameIsReadUpToTwoHundredAndFiftySixSteps() {
        Schemas s = schemas(map("tree", json(TREE)));
        for (int steps : new int[] {255, 257, 20_001}) {
            String name = "children.0.".repeat((steps - 1) / 2) + "name";
            Object read = s.get("tree").fromFormData(Collections.singletonMap(name, List.of("leaf")));
            assertEquals(steps == 255, ((Map<?, ?>) read).containsKey("children"), steps + " steps");
        }
    }

    @Test
    void aFieldsPathAsLongAsARequestLikesIsJudgedAloneInAView() {
        Schemas s = schemas(map("tree", json(TREE)));
        String path = "children.0.".repeat(20_000) + "name";
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            SchemaHandle view = s.get("tree").withInput(map("name", "root"));
            assertEquals("type", view.field(path).validate(1).getIssues().get(0).getCode());
            assertTrue(view.field(path).isValid("leaf"));
            assertEquals(RenderAs.TEXT, view.field(path).withInput("leaf").getRenderAs());
            assertEquals(List.of(), view.getDependents(path));
            assertEquals(s.get("tree").getDependents("name"), s.get("tree").getDependents(path));
        });
    }

    @Test
    void theDependentsOfAWideOptionalGroupAreListedOnceEach() {
        Map<String, Object> fields = map();
        for (int at = 0; at < 3_000; at++) fields.put("f" + at, map("type", "string"));
        Schemas s = schemas(map("form", map("hash", "f", "type", "object",
            "properties", map("group", map("type", "object", "properties", fields)))));
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertEquals(2_999, s.get("form").getDependents("group.f0").size()));
    }

    @Test
    void aValueTooDeepForASmallThreadFailsClosed() throws Exception {
        Schemas s = schemas(map("tree", json(TREE)));
        Map<String, Object> tree = map("name", "leaf");
        for (int level = 1; level < 128; level++) tree = map("children", List.of(tree));
        Map<String, Object> value = tree;
        List<Object> answered = Collections.synchronizedList(new ArrayList<>());
        Thread small = new Thread(null, () -> {
            try {
                answered.add(codes(s.validate("tree", value)));
                answered.add(codes(s.get("tree").validateAsync(value).join()));
            } catch (Throwable thrown) {
                answered.add(thrown);
            }
        }, "small", 160 * 1024);
        small.start();
        small.join();
        assertEquals(2, answered.size(), answered.toString());
        for (Object each : answered) assertTrue(each.equals(List.of("refineError")) || each.equals(List.of()), String.valueOf(each));
    }

    // What the fields of a view share

    private static Map<String, Object> wide(String extra) {
        Map<String, Object> properties = map();
        for (int at = 0; at < 100; at++) properties.put("f" + at, map("type", "string"));
        Map<String, Object> form = map("hash", "f", "type", "object", "properties", properties);
        form.putAll(json("{" + extra + "}"));
        return form;
    }

    private static Map<String, Object> xs() {
        Map<String, Object> values = map();
        for (int at = 0; at < 100; at++) values.put("f" + at, "x");
        return values;
    }

    /** A map that counts how often its entries are listed, as every walk through it does. */
    private static final class Counted extends LinkedHashMap<String, Object> {
        int walks;

        Counted(Map<String, Object> values) {
            super(values);
        }

        @Override
        public java.util.Set<Map.Entry<String, Object>> entrySet() {
            walks++;
            return super.entrySet();
        }

        @Override
        public void forEach(java.util.function.BiConsumer<? super String, ? super Object> action) {
            walks++;
            super.forEach(action);
        }
    }

    @Test
    void theViewsOwnValuesAreReadOnceForAllItsFields() {
        Map<String, Object> form = wide("'issues':[{'key':'same','path':'f1','message':'Not the same',"
            + "'conditions':{'input':'f0','operator':'equals','valueFrom':{'input':'f1'}}}]");
        @SuppressWarnings("unchecked")
        Map<String, Object> properties = (Map<String, Object>) form.get("properties");
        properties.put("code", map("type", "string", "excluded", true));
        Schemas s = schemas(map("form", form));
        Map<String, Object> values = xs();
        values.put("code", "secret");
        Counted watched = new Counted(values);
        SchemaHandle view = s.get("form").withInput(watched);
        List<String> failing = new ArrayList<>();
        for (int at = 0; at < 100; at++) if (!view.field("f" + at).isValid("x")) failing.add("f" + at);
        assertEquals(List.of("f1"), failing);
        assertTrue(watched.walks < 20, "walked " + watched.walks + " times");
        // A field with a value of its own is judged among the others as they are, and the view stays.
        assertTrue(view.field("f1").isValid("y"));
        assertTrue(view.field("f0").isValid("y"));
        assertTrue(!view.field("f1").isValid("x"));
    }

    @Test
    void aModulesContextIsAskedForEveryTime() {
        List<Object> countries = new ArrayList<>(List.of("nl"));
        Map<String, Object> form = wide("'issues':[{'key':'closed','path':'f1','message':'Closed',"
            + "'conditions':{'attribute':'countries','operator':'includes','value':'be'}}]");
        Featurevisor f = instance(map("form", form));
        f.addModule(new FeaturevisorModule("country").beforeEvaluation(options -> {
            Map<String, Object> context = new LinkedHashMap<>(options.getContext());
            // The same list each time, changed in place.
            context.put("countries", countries);
            options.context(context);
            return options;
        }));
        SchemaHandle view = Schemas.create(f).get("form").withInput(xs());
        assertTrue(view.field("f1").isValid("x"));
        countries.add("be");
        assertTrue(!view.field("f1").isValid("x"));
        countries.remove("be");
        assertTrue(view.field("f1").isValid("x"));
    }

    @Test
    void aFieldsOwnObjectIsTheCallersToChange() {
        Schemas s = schemas(map("form", json("{'hash':'f','type':'object','properties':{'address':"
            + "{'type':'object','properties':{'city':{'type':'string','trim':true}}}}}")));
        Map<String, Object> address = map("city", " Utrecht ");
        SchemaHandle view = s.get("form").withInput(map("address", address));
        @SuppressWarnings("unchecked")
        Map<String, Object> value = (Map<String, Object>) view.field("address").validate(address).getValue();
        assertEquals(map("city", "Utrecht"), value);
        value.put("city", "changed");
        assertEquals(map("city", "Utrecht"), view.field("address").validate(address).getValue());
        assertEquals("Utrecht", view.field("address.city").validate(" Utrecht ").getValue());
    }

    @Test
    void aFieldIsOneHandleHoweverItsPathIsWrittenOrWalked() {
        Schemas s = schemas(map("tree", json(TREE)));
        for (SchemaHandle handle : List.of(s.get("tree"), s.get("tree").withInput(map("children", List.of(map(), map()))))) {
            SchemaHandle field = handle.field("children.1.name");
            assertSame(field, handle.field("children[1].name"));
            assertSame(field, handle.field("children").field(1).field("name"));
            assertSame(field, handle.field("children.1").getFields().stream().filter(each -> each.getName().equals("name")).findFirst().get());
            SchemaHandle row = handle.field("children.1").withInput(map("name", "x"));
            assertNotSame(field, row.field("name"));
            assertEquals("children[1].name".replace("[1]", ".1"), row.field("name").getPath());
        }
    }

    // Listeners registered before the schemas instance

    private static final Map<String, Object> FORM = json("{'hash':'one','type':'object',"
        + "'properties':{'vat':{'type':'string'},'admin':{'type':'boolean'}},'required':[],'mutations':["
        + "{'key':'nl','conditions':{'attribute':'country','operator':'equals','value':'nl'},"
        + "'operations':[{'op':'append','path':['required'],'value':'vat'}]},"
        + "{'key':'beta','conditions':{'feature':'beta'},"
        + "'operations':[{'op':'set','path':['properties','admin','excluded'],'value':true}]}]}");

    private static final class Heard {
        final Featurevisor f;
        final List<Object> heard = new ArrayList<>();
        final Object before;
        final SchemaHandle handle;
        final String version;

        Heard(FeaturevisorEventName event) {
            f = instance(map("form", FORM));
            f.setContext(map("userId", "user-1"));
            List<java.util.function.Supplier<Object>> say = new ArrayList<>();
            f.on(event, details -> heard.add(say.get(0).get()));
            Schemas s = Schemas.create(f);
            handle = s.get("form");
            SchemaHandle view = handle.withInput(map());
            say.add(() -> List.of(
                handle.getFieldConstraints().get("vat").isRequired(), handle.field("admin").isExcluded(),
                view.getFieldConstraints().get("vat").isRequired(), view.field("admin").isExcluded(),
                codes(s.validate("form", map("admin", 1)))));
            before = say.get(0).get();
            version = handle.getVersion();
        }
    }

    private static List<Object> said(boolean required, boolean excluded, String... codes) {
        return List.of(required, excluded, required, excluded, List.of(codes));
    }

    @Test
    void aListenerRegisteredBeforeReadsAChangeOfTheContext() {
        Heard heard = new Heard(FeaturevisorEventName.CONTEXT_SET);
        assertEquals(said(false, false, "type"), heard.before);
        heard.f.setContext(map("country", "nl"));
        assertEquals(List.of(said(true, false, "required", "type")), heard.heard);
        assertNotEquals(heard.version, heard.handle.getVersion());
    }

    @Test
    void aListenerRegisteredBeforeReadsAChangeOfAStickyFeature() {
        Heard heard = new Heard(FeaturevisorEventName.STICKY_FEATURES_SET);
        heard.f.setStickyFeatures(map("beta", map("enabled", true)));
        assertEquals(List.of(said(false, true)), heard.heard);
    }

    @Test
    void aListenerRegisteredBeforeReadsANewDatafile() throws Exception {
        for (String revision : new String[] {"2", "1"}) {
            Heard heard = new Heard(FeaturevisorEventName.DATAFILE_SET);
            Map<String, Object> next = new LinkedHashMap<>(FORM);
            next.put("hash", "two");
            next.put("required", List.of("vat"));
            next.remove("mutations");
            heard.f.setDatafile(com.featurevisor.sdk.DatafileContent.fromJson(datafile(map("form", next), revision)));
            assertEquals(List.of(said(true, false, "required", "type")), heard.heard);
        }
    }

    // Threads and memory

    @Test
    void checksThatAnswerOnOtherThreadsWordTheirOwnRow() throws Exception {
        Schemas s = schemas(map("team", json("{'hash':'t','type':'object','properties':{'rows':{'type':'array','items':"
            + "{'type':'object','properties':{'role':{'type':'string'},'email':{'type':'string'}},'mutations':["
            + "{'key':'admin','conditions':{'input':'role','operator':'equals','value':'a'},"
            + "'operations':[{'op':'set','path':['properties','email','annotations'],'value':{'title':'Admin email'}}]}]}}}}")));
        List<Object> rows = new ArrayList<>();
        for (int row = 0; row < 200; row++) rows.add(map("role", row % 2 == 0 ? "a" : "b", "email", "x"));
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            SchemaHandle team = s.get("team", new HandleOptions().refine(
                Refinement.async("free", "rows[].email", (email, info) -> CompletableFuture.supplyAsync(() -> false, pool))));
            for (int run = 0; run < 100; run++) {
                List<SchemaIssue> issues = team.validateAsync(map("rows", rows)).get(30, TimeUnit.SECONDS).getIssues();
                assertEquals(200, issues.size());
                for (SchemaIssue issue : issues) {
                    int row = (Integer) issue.getPath().get(1);
                    assertEquals(row % 2 == 0 ? "Admin email" : null, issue.getParams().get("title"), "row " + row);
                }
            }
        } finally {
            pool.shutdown();
        }
    }

    private static void collect(WeakReference<?> reference) throws InterruptedException {
        for (int attempt = 0; attempt < 100 && reference.get() != null; attempt++) {
            System.gc();
            Thread.sleep(10);
        }
    }

    @Test
    void sharedOptionsDoNotKeepASchemasInstance() throws Exception {
        HandleOptions shared = new HandleOptions().message("name", "type", "Text, please.");
        Schemas s = schemas(map("tree", json(TREE)));
        assertTrue(s.get("tree", shared).isValid(map("name", "a")));
        assertSame(s.get("tree", shared), s.get("tree", shared));
        WeakReference<Schemas> reference = new WeakReference<>(s);
        s.close();
        s = null;
        collect(reference);
        assertNull(reference.get());
    }

    @Test
    void optionsNoLongerUsedTakeTheirHandlesWithThem() throws Exception {
        Schemas s = schemas(map("tree", json(TREE)));
        HandleOptions once = new HandleOptions();
        WeakReference<SchemaHandle> reference = new WeakReference<>(s.get("tree", once));
        once = null;
        for (int attempt = 0; attempt < 100 && reference.get() != null; attempt++) {
            System.gc();
            Thread.sleep(10);
            // Entries whose options are gone are dropped when the map is next used.
            s.get("tree", new HandleOptions());
        }
        assertNull(reference.get());
    }
}

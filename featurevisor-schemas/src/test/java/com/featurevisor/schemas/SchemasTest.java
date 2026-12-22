package com.featurevisor.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.featurevisor.sdk.Featurevisor;
import com.featurevisor.sdk.FeaturevisorLogLevel;
import com.featurevisor.sdk.FeaturevisorUnsubscribe;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class SchemasTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String SCHEMAS = "{"
        + "\"signUp\":{\"hash\":\"s1\",\"type\":\"object\","
        + "  \"properties\":{"
        + "    \"username\":{\"type\":\"string\",\"minLength\":3,\"annotations\":{\"title\":\"Username\"}},"
        + "    \"password\":{\"type\":\"string\",\"minLength\":8},"
        + "    \"confirm\":{\"type\":\"string\"},"
        + "    \"city\":{\"type\":\"string\"},"
        + "    \"country\":{\"type\":\"string\",\"enum\":[\"nl\",\"de\"]},"
        + "    \"code\":{\"type\":\"string\",\"pattern\":\"^[A-Z]{2}$\"},"
        + "    \"tags\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}"
        + "  },"
        + "  \"required\":[\"username\",\"password\"]},"
        + "\"spaced\":{\"hash\":\"p1\",\"type\":\"string\",\"pattern\":\"^a\\\\sb$\"},"
        + "\"braces\":{\"hash\":\"b1\",\"type\":\"string\",\"pattern\":\"^a{$\"},"
        + "\"dots\":{\"hash\":\"d1\",\"type\":\"string\",\"pattern\":\"^a.b$\"},"
        + "\"broken\":{\"hash\":\"x1\",\"type\":\"string\",\"pattern\":\"(\"}"
        + "}";

    private static String datafile(String revision, String schemas) {
        return "{\"schemaVersion\":\"4\",\"revision\":\"" + revision + "\",\"segments\":{},\"features\":{},\"variables\":{},\"schemas\":" + schemas + "}";
    }

    private final List<String> diagnostics = Collections.synchronizedList(new ArrayList<>());

    private Featurevisor instance() {
        return Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile("1", SCHEMAS))
            .logLevel(FeaturevisorLogLevel.WARN)
            .onDiagnostic(diagnostic -> diagnostics.add(diagnostic.getCode())));
    }

    private static Map<String, Object> valid() {
        return Map.of("username", "ada", "password", "long enough", "confirm", "long enough");
    }

    public static final class Request {
        private final String username;
        private final String password;

        Request(String username, String password) {
            this.username = username;
            this.password = password;
        }

        public String getUsername() { return username; }
        public String getPassword() { return password; }
    }

    @Test
    void validatesMapsJsonNodesAndObjectsJacksonCanConvert() {
        Schemas schemas = Schemas.create(instance());
        assertTrue(schemas.validate("signUp", valid()).isValid());
        assertTrue(schemas.isValid("signUp", JSON.valueToTree(valid())));
        ValidationResult result = schemas.validate("signUp", new Request("ad", "short"));
        assertEquals(List.of("minLength", "minLength"), codes(result));
        assertEquals(List.of(List.of("username"), List.of("password")), paths(result));
        // A list can be an array or a collection too.
        assertTrue(schemas.isValid("signUp", Map.of("username", "ada", "password", "long enough", "tags", new String[] { "a" })));
        assertTrue(schemas.isValid("signUp", Map.of("username", "ada", "password", "long enough", "tags", new LinkedHashSet<>(List.of("a")))));
        assertEquals("number", schemas.validate("signUp", Map.of("username", 5, "password", "long enough")).getIssues().get(0).getParams().get("received"));
    }

    @Test
    void parseThrowsWithTheIssuesAndFlattensThem() {
        Schemas schemas = Schemas.create(instance());
        Map<String, Object> value = valid();
        assertSame(value, schemas.parse("signUp", value));
        SchemaValidationException error = assertThrows(SchemaValidationException.class,
            () -> schemas.parse("signUp", Map.of("password", "x")));
        assertEquals("signUp", error.getSchema());
        // A titled field words its own issue.
        assertEquals("signUp: 2 issues. Username is required.", error.getMessage());
        assertEquals(List.of("Username is required."), error.flatten().getFieldErrors().get("username"));
        assertEquals(List.of("Value at \"password\" must be at least 8 characters long (got 1)."),
            error.flatten().getFieldErrors().get("password"));
    }

    @Test
    void wordsIssuesFromTheFormTheApplicationAndTheTranslator() {
        SchemasOptions options = new SchemasOptions()
            .message("required", "{title} is needed")
            .message("minLength", (params, info) -> "At least " + params.get("minLength"));
        Schemas schemas = Schemas.create(instance(), options);
        ValidationResult result = schemas.validate("signUp", Map.of("password", "x"));
        assertEquals(List.of("Username is needed", "At least 8"), messages(result));

        HandleOptions form = new HandleOptions().message("password", "minLength", "Use {minLength} characters or more");
        assertEquals(List.of("Username is needed", "Use 8 characters or more"),
            messages(schemas.get("signUp", form).validate(Map.of("password", "x"))));

        Schemas translated = Schemas.create(instance(), new SchemasOptions()
            .translator((issue, info) -> issue.getCode().equals("required") ? "Vereist" : null));
        assertEquals("Vereist", translated.validate("signUp", Map.of("password", "long enough")).getIssues().get(0).getMessage());
    }

    @Test
    void refinementsRunAfterTheRulesWhereTheyFoundNothing() {
        Refinement match = Refinement.of("passwordsMatch", "confirm", (value, info) -> value.equals(info.read("password")))
            .reads("password").message("Passwords must match");
        Refinement taken = Refinement.async("usernameFree", "username",
            (value, info) -> CompletableFuture.supplyAsync(() -> !"taken".equals(value)));
        Refinement broken = Refinement.of("broken", "city", (value, info) -> { throw new IllegalStateException("down"); });
        SchemaHandle signUp = Schemas.create(instance()).get("signUp", new HandleOptions().refine(match, taken, broken));

        assertTrue(signUp.validate(valid()).isValid());
        Map<String, Object> wrong = Map.of("username", "taken", "password", "long enough", "confirm", "other", "city", "Utrecht");
        ValidationResult result = signUp.validateAsync(wrong).join();
        assertEquals(List.of("refine", "refine", "refineError"), codes(result));
        assertEquals("Passwords must match", result.getIssues().get(0).getMessage());
        assertEquals(Map.of("refine", "usernameFree", "title", "Username"), result.getIssues().get(1).getParams());
        assertEquals("Value at \"city\" could not be checked.", result.getIssues().get(2).getMessage());

        // A rule's issue at the field, or in a field a check reads, holds the check back.
        ValidationResult held = signUp.validate(Map.of("username", "ab", "password", "short", "confirm", "other"));
        assertEquals(List.of("minLength", "minLength"), codes(held));
    }

    @Test
    void optionSourcesLookUpValuesAndSuggestChoices() {
        Map<String, String> cities = Map.of("utrecht", "Utrecht", "rotterdam", "Rotterdam", "amsterdam", "Amsterdam");
        OptionSource source = OptionSource.of("cities", "city")
            .search((query, info) -> {
                List<Object> found = new ArrayList<>();
                cities.forEach((value, title) -> {
                    if (title.toLowerCase().startsWith(query.toLowerCase())) found.add(Map.of("value", value, "title", title));
                });
                return found;
            })
            .lookup((value, info) -> cities.containsKey(value) ? Map.of("title", cities.get(value)) : null);
        SchemaHandle signUp = Schemas.create(instance()).get("signUp", new HandleOptions().optionSource(source));
        SchemaHandle city = signUp.field("city");

        assertTrue(city.canSearch());
        assertFalse(signUp.field("username").canSearch());
        List<SchemaOption> suggestions = city.search("ut").join();
        assertEquals(1, suggestions.size());
        assertEquals("utrecht", suggestions.get(0).getValue());
        assertEquals("Utrecht", suggestions.get(0).getTitle());
        assertEquals("Rotterdam", city.lookup("rotterdam").join().getTitle());
        assertNull(city.lookup("amstelveen").join());
        // The schema's own choices come first.
        assertEquals("nl", signUp.field("country").lookup("nl").join().getValue());

        Map<String, Object> value = Map.of("username", "ada", "password", "long enough", "city", "amstelveen");
        ValidationResult result = signUp.validate(value);
        assertEquals(List.of("enum"), codes(result));
        assertEquals(Map.of("optionSource", "cities"), result.getIssues().get(0).getParams());
        assertEquals("Value at \"city\" is not one of its choices.", result.getIssues().get(0).getMessage());

        SchemaHandle async = Schemas.create(instance()).get("signUp", new HandleOptions().optionSource(
            OptionSource.of("cities", "city").lookupAsync((found, info) -> CompletableFuture.completedFuture(Optional.empty()))));
        assertEquals(List.of("enum"), codes(async.validate(value)));
    }

    @Test
    void patternsMeanWhatTheyMeanInJavaScript() {
        Schemas schemas = Schemas.create(instance());
        // A dollar sign is the end of the value, never a final line break.
        assertTrue(schemas.isValid("signUp", Map.of("username", "ada", "password", "long enough", "code", "DE")));
        assertFalse(schemas.isValid("signUp", Map.of("username", "ada", "password", "long enough", "code", "DE\n")));
        // A whitespace class takes JavaScript's whitespace, such as a no break space.
        assertTrue(schemas.isValid("spaced", "a b"));
        assertTrue(schemas.isValid("spaced", "a﻿b"));
        // A brace that starts no quantifier does not compile with the u flag, so it fails every value, as in JavaScript.
        assertFalse(schemas.isValid("braces", "a{"));
        // The u flag reads code points, so a dot takes an emoji whole.
        assertTrue(schemas.isValid("dots", "a\uD83D\uDE00b"));
        // A dot takes U+0085, as JavaScript's does, and no line break.
        assertTrue(schemas.isValid("dots", "a\u0085b"));
        assertFalse(schemas.isValid("dots", "a\nb"));
        // A pattern Java cannot compile fails every value, and says so once.
        assertEquals(List.of("pattern"), codes(schemas.validate("broken", "x")));
        schemas.validate("broken", "y");
        assertEquals(2, Collections.frequency(diagnostics, "schema_pattern_unsupported"));
    }

    @Test
    void aMissingSchemaOrFieldIsAnIssueReportedOnce() {
        Schemas schemas = Schemas.create(instance());
        ValidationResult missing = schemas.validate("nothing", Map.of());
        assertEquals(List.of("schemaNotFound"), codes(missing));
        assertEquals("Schema \"nothing\" was not found.", missing.getIssues().get(0).getMessage());
        schemas.validate("nothing", Map.of());
        assertEquals(1, Collections.frequency(diagnostics, "schema_not_found"));
        assertEquals(Map.of("schema", "signUp", "field", "address.city"),
            schemas.get("signUp").field("address.city").validate("x").getIssues().get(0).getParams());
        assertEquals(List.of("signUp", "spaced", "braces", "dots", "broken"), schemas.getKeys());
        assertTrue(schemas.has("signUp"));
        assertFalse(schemas.has("nothing"));
    }

    @Test
    void handlesReadTheCurrentDatafileAndTellWhenTheirSchemaChanges() {
        Featurevisor f = instance();
        Schemas schemas = Schemas.create(f);
        SchemaHandle signUp = schemas.get("signUp");
        assertSame(signUp, schemas.get("signUp"));
        assertSame(signUp.field("username"), signUp.field("username"));
        AtomicInteger changes = new AtomicInteger();
        FeaturevisorUnsubscribe stop = signUp.subscribe(changes::incrementAndGet);
        assertEquals(3, signUp.field("username").getConstraints().getMinLength());

        // A datafile that leaves the schema alone changes nothing.
        f.setDatafile(datafile("2", "{}"));
        assertEquals(0, changes.get());
        f.setDatafile(datafile("3", "{\"signUp\":{\"hash\":\"s2\",\"type\":\"object\",\"properties\":{\"username\":{\"type\":\"string\",\"minLength\":5}}}}"));
        assertEquals(1, changes.get());
        assertEquals(5, signUp.field("username").getConstraints().getMinLength());
        assertEquals(List.of("minLength"), codes(signUp.validate(Map.of("username", "ada"))));
        stop.unsubscribe();
        f.setDatafile(datafile("4", "{\"signUp\":{\"hash\":\"s3\",\"type\":\"object\"}}"));
        assertEquals(1, changes.get());
    }

    @Test
    void aSchemaThatReferencesItselfFollowsTheValueAndFailsALoopClosed() {
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile("1", "{"
                + "\"list\":{\"hash\":\"l1\",\"type\":\"array\",\"items\":{\"oneOf\":[{\"schema\":\"list\"},{\"type\":\"string\"}]}},"
                + "\"tree\":{\"hash\":\"t1\",\"oneOf\":[{\"schema\":\"tree\"},{\"type\":\"string\"}]}}"))
            .logLevel(FeaturevisorLogLevel.WARN)
            .onDiagnostic(diagnostic -> diagnostics.add(diagnostic.getCode())));
        Schemas schemas = Schemas.create(f);
        assertTrue(schemas.isValid("list", List.of("a", List.of("b", List.of("c")))));
        assertEquals(List.of("oneOf"), codes(schemas.validate("list", List.of(1))));
        // A reference that comes back to its schema at the same value fails closed at once, so both branches take it.
        assertEquals(List.of("oneOf"), codes(schemas.validate("tree", "a")));
        assertEquals(List.of("oneOf"), codes(schemas.validate("tree", 1)));
        assertEquals(1, Collections.frequency(diagnostics, "schema_reference_depth"));
    }

    @Test
    void instancesShareAnSdkInstanceAndCloseCleanly() {
        Featurevisor f = instance();
        Schemas first = Schemas.create(f);
        Schemas second = Schemas.create(f);
        assertTrue(first.isValid("signUp", valid()));
        assertTrue(second.isValid("signUp", valid()));
        assertFalse(diagnostics.contains("duplicate_module"));
        first.close();
        assertTrue(second.isValid("signUp", valid()));
        try (Schemas third = Schemas.create(f)) {
            assertTrue(third.isValid("signUp", valid()));
        }
        assertFalse(diagnostics.contains("duplicate_module"));
    }

    @Test
    void validatesFromManyThreadsAtOnce() throws Exception {
        Schemas schemas = Schemas.create(instance());
        SchemaHandle signUp = schemas.get("signUp");
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int index = 0; index < 400; index++) {
            int at = index;
            results.add(pool.submit(() -> at % 2 == 0
                ? signUp.isValid(valid())
                : !signUp.isValid(Map.of("username", "a", "password", "b"))));
        }
        for (Future<Boolean> result : results) assertTrue(result.get());
        pool.shutdown();
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
    }

    private static List<String> codes(ValidationResult result) {
        List<String> codes = new ArrayList<>();
        for (SchemaIssue issue : result.getIssues()) codes.add(issue.getCode());
        return codes;
    }

    private static List<Object> paths(ValidationResult result) {
        List<Object> paths = new ArrayList<>();
        for (SchemaIssue issue : result.getIssues()) paths.add(issue.getPath());
        return paths;
    }

    private static List<String> messages(ValidationResult result) {
        List<String> messages = new ArrayList<>();
        for (SchemaIssue issue : result.getIssues()) messages.add(issue.getMessage());
        return messages;
    }

    @Test
    void contextAModuleAddsReachesMutationsIssueEntriesAndViewsAsItReachesFlags() {
        String schemas = "{\"signUp\":{\"hash\":\"s1\",\"type\":\"object\","
            + "\"properties\":{\"taxId\":{\"type\":\"string\"},\"name\":{\"type\":\"string\"}},"
            + "\"mutations\":[{\"key\":\"dutch\","
            + "  \"conditions\":[{\"attribute\":\"country\",\"operator\":\"equals\",\"value\":\"nl\"}],"
            + "  \"operations\":[{\"op\":\"appendUnique\",\"path\":[\"required\"],\"value\":\"taxId\"}]}],"
            + "\"issues\":[{\"key\":\"noAda\","
            + "  \"conditions\":[\"dutch\",{\"input\":\"name\",\"operator\":\"equals\",\"value\":\"Ada\"}],"
            + "  \"path\":\"name\",\"message\":\"Pick another name\"}]}}";
        String datafile = "{\"schemaVersion\":\"4\",\"revision\":\"1\",\"features\":{},\"variables\":{},"
            + "\"segments\":{\"dutch\":{\"conditions\":[{\"attribute\":\"country\",\"operator\":\"equals\",\"value\":\"nl\"}]}},"
            + "\"schemas\":" + schemas + "}";
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile)
            .logLevel(FeaturevisorLogLevel.FATAL));
        List<String> seen = Collections.synchronizedList(new ArrayList<>());
        f.addModule(new com.featurevisor.sdk.FeaturevisorModule("geo").beforeEvaluation(options -> {
            seen.add(options.getType() + " " + options.getKey());
            Map<String, Object> context = new java.util.HashMap<>(options.getContext());
            context.put("country", "nl");
            return options.copy().context(context);
        }));
        Schemas s = Schemas.create(f);

        // The entry about the name reads no field, so a missing VAT number does not hold it back.
        assertEquals(List.of("required taxId", "refine name"), codesAt(s.validate("signUp", Map.of("name", "Ada"))));
        assertEquals(List.of("refine name"), codesAt(s.validate("signUp", Map.of("name", "Ada", "taxId", "x"))));
        assertTrue(s.get("signUp").withInput(Map.of()).field("taxId").getConstraints().isRequired());
        // One evaluation per validation and per view, each the schema's own.
        assertFalse(seen.isEmpty());
        for (String evaluation : seen) assertEquals("schema signUp", evaluation);
    }

    @Test
    void aFieldKeyThatStartsWithADigitButIsNotAnIndexGivesTheHandleAtGives() {
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile("1", "{\"login\":{\"hash\":\"l1\",\"type\":\"object\",\"properties\":{"
                + "\"2fa\":{\"type\":\"string\"},\"01\":{\"type\":\"string\"},\"a.b\":{\"type\":\"string\"}}}}"))
            .logLevel(FeaturevisorLogLevel.WARN));
        SchemaHandle login = Schemas.create(f).get("login");
        List<SchemaHandle> fields = login.getFields();
        assertEquals(List.of("01", "2fa", "a.b"), List.of(fields.get(0).getName(), fields.get(1).getName(), fields.get(2).getName()));
        assertSame(login.field("01"), fields.get(0));
        assertSame(login.field("2fa"), fields.get(1));
        assertEquals("2fa", fields.get(1).getPath());
    }

    @Test
    void aNodeCompilesOnceForTheInstanceWhateverHandleAsksForIt() {
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile("1", "{\"list\":{\"hash\":\"l1\",\"type\":\"array\"}}"))
            .logLevel(FeaturevisorLogLevel.WARN));
        Store store = new Store(f);
        try {
            Resolver.Resolved root = store.resolve("list");
            assertSame(root.validate, store.resolve("list").validate);
            assertSame(root.validate, store.compile(root.node));
            // Every item of an array without `items` is the same node, so a view's fields share a validator too.
            Store.Location first = Store.locate(store, root.node, Paths.parse("[0]"), List.of(), List.of(), null);
            Store.Location second = Store.locate(store, root.node, Paths.parse("[1]"), List.of(), List.of(), null);
            assertSame(first.node, second.node);
        } finally {
            store.close();
        }
    }

    @Test
    void compiledNodesSurviveADatafileThatLeavesThemAloneForOneChangeAndGoAfterTwo() {
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile("1", SCHEMAS))
            .logLevel(FeaturevisorLogLevel.WARN));
        Store store = new Store(f);
        try {
            Resolver.Resolved first = store.resolve("signUp");
            // A merge whose patch leaves the schemas section out keeps the entry objects.
            f.setDatafile("{\"schemaVersion\":\"4\",\"revision\":\"2\",\"segments\":{},\"features\":{},\"variables\":{}}", false);
            assertSame(first.node, store.entry("signUp"));
            assertSame(first.validate, store.resolve("signUp").validate);
            // The hit moved into the new generation, so it outlives the next change as well.
            f.setDatafile("{\"schemaVersion\":\"4\",\"revision\":\"3\",\"segments\":{},\"features\":{},\"variables\":{}}", false);
            assertSame(first.validate, store.resolve("signUp").validate);
            // A node nobody asked for through two changes is gone.
            Resolver.Resolved unused = store.resolve("spaced");
            f.setDatafile("{\"schemaVersion\":\"4\",\"revision\":\"4\",\"segments\":{},\"features\":{},\"variables\":{}}", false);
            f.setDatafile("{\"schemaVersion\":\"4\",\"revision\":\"5\",\"segments\":{},\"features\":{},\"variables\":{}}", false);
            assertSame(unused.node, store.entry("spaced"));
            assertFalse(unused.validate == store.resolve("spaced").validate);
        } finally {
            store.close();
        }
    }

    private static List<String> codesAt(ValidationResult result) {
        List<String> codes = new ArrayList<>();
        for (SchemaIssue issue : result.getIssues()) {
            StringBuilder path = new StringBuilder();
            for (Object part : issue.getPath()) path.append(path.length() == 0 ? "" : ".").append(part);
            codes.add(issue.getCode() + " " + path);
        }
        return codes;
    }
}

package com.featurevisor.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.featurevisor.sdk.Featurevisor;
import com.featurevisor.sdk.FeaturevisorLogLevel;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** What reading a form's input does that the shared fixtures cannot hold: Java's own types, threads and sizes. */
class SchemasFormsTest {
    private static final String SCHEMAS = "{"
        + "\"signUp\":{\"hash\":\"s1\",\"type\":\"object\","
        + "  \"properties\":{"
        + "    \"name\":{\"type\":\"string\",\"trim\":true,\"blank\":\"absent\",\"minLength\":2},"
        + "    \"age\":{\"type\":\"number\",\"blank\":\"absent\",\"minimum\":18},"
        + "    \"code\":{\"type\":\"string\",\"excluded\":true},"
        + "    \"id\":{\"type\":\"integer\"},"
        + "    \"tags\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"uniqueItems\":true},"
        + "    \"checkIn\":{\"type\":\"string\",\"format\":\"date\"}"
        + "  },"
        + "  \"required\":[\"name\"]},"
        + "\"plain\":{\"hash\":\"p1\",\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"}},\"required\":[\"name\"]}"
        + "}";

    private static Schemas schemas() {
        String datafile = "{\"schemaVersion\":\"4\",\"revision\":\"1\",\"segments\":{},\"features\":{},\"variables\":{},\"schemas\":" + SCHEMAS + "}";
        return Schemas.create(Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile).logLevel(FeaturevisorLogLevel.FATAL)));
    }

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) map.put((String) pairs[index], pairs[index + 1]);
        return map;
    }

    public static final class Request {
        private final String name;

        Request(String name) {
            this.name = name;
        }

        public String getName() { return name; }
    }

    @Test
    void aNumberThatIsNotOneIsAbsentWhereBlankSaysSo() {
        Schemas schemas = schemas();
        Map<String, Object> value = map("name", "Ada", "age", Double.NaN);
        assertTrue(schemas.get("signUp").validate(value).isValid());
        assertEquals(map("name", "Ada"), schemas.get("signUp").withInput(value).getPayload());
        // Without that, it is a number that is not finite.
        assertEquals("type", schemas.get("signUp").validate(map("name", "Ada", "id", Double.NaN)).getIssues().get(0).getCode());
    }

    @Test
    void whiteSpaceIsJavaScriptsAndNotJavas() {
        Schemas schemas = schemas();
        // U+FEFF and U+00A0 are white space to JavaScript and U+0085 is not.
        assertEquals(map("name", "Ada"), schemas.get("signUp").parse(map("name", "﻿ Ada ﻿")));
        assertEquals(map("name", "\u0085Ada"), schemas.get("signUp").parse(map("name", "\u0085Ada")));
        // Text left empty is a value unless blank says otherwise, and here blank does.
        assertEquals("required", schemas.get("signUp").validate(map("name", "﻿ ")).getIssues().get(0).getCode());
    }

    @Test
    void aValueTheRulesReadAsItIsComesBackAsGivenAndOneTheyChangeDoesNot() {
        Schemas schemas = schemas();
        Request request = new Request("Ada");
        assertSame(request, schemas.get("plain").validate(request).getValue());
        Map<String, Object> plain = map("name", "Ada");
        assertSame(plain, schemas.get("signUp").validate(plain).getValue());

        Map<String, Object> given = map("name", " Ada ", "code", "x", "age", "");
        Map<String, Object> before = new LinkedHashMap<>(given);
        Object read = schemas.get("signUp").parse(given);
        assertEquals(map("name", "Ada"), read);
        assertNotSame(given, read);
        // The value given never changes.
        assertEquals(before, given);
    }

    @Test
    void textANumberCannotHoldStaysText() {
        Schemas schemas = schemas();
        Map<String, List<String>> data = new LinkedHashMap<>();
        data.put("name", List.of("Ada"));
        data.put("id", List.of("12345678901234567890"));
        Object read = schemas.get("signUp").fromFormData(data);
        assertEquals("12345678901234567890", ((Map<?, ?>) read).get("id"));
        data.put("id", List.of("42"));
        assertEquals(42L, ((Map<?, ?>) schemas.get("signUp").fromFormData(data)).get("id"));
    }

    @Test
    void aLongListIsCheckedForRepeatsInOnePass() {
        Schemas schemas = schemas();
        List<Object> tags = new ArrayList<>();
        for (int index = 0; index < 200_000; index++) tags.add("tag-" + index);
        long started = System.nanoTime();
        assertTrue(schemas.get("signUp").validate(map("name", "Ada", "tags", tags)).isValid());
        tags.add("tag-7");
        SchemaResult repeated = schemas.get("signUp").validate(map("name", "Ada", "tags", tags));
        assertEquals(List.of("tags"), repeated.getIssues().get(0).getPath());
        assertEquals(200_000, repeated.getIssues().get(0).getParams().get("index"));
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 5_000);
    }

    @Test
    void handlesSharedBetweenThreadsAnswerAlike() throws Exception {
        Schemas schemas = schemas();
        SchemaHandle handle = schemas.get("signUp");
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<String>> answers = new ArrayList<>();
            for (int thread = 0; thread < 64; thread++) {
                int at = thread;
                answers.add(pool.submit(() -> {
                    Map<String, Object> value = map("name", " Ada " + at % 2 + " ", "code", "x", "age", "");
                    SchemaHandle view = handle.withInput(value);
                    SchemaResult result = handle.validate(value);
                    return result.getValue() + " " + view.getPayload() + " " + view.getProgress() + " " + view.field("code").isExcluded()
                        + " " + handle.startingValues(value) + " " + handle.getDependents("name");
                }));
            }
            List<String> seen = new ArrayList<>();
            for (Future<String> answer : answers) seen.add(answer.get(30, TimeUnit.SECONDS));
            assertEquals(2, seen.stream().distinct().count());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void ordersIssuesAsTheFormIsRead() {
        Schemas schemas = schemas();
        SchemaHandle handle = schemas.get("signUp");
        Map<String, Object> value = map("age", 3, "extra", 1, "tags", List.of("a", "a"), "id", 1.5);
        SchemaHandle view = handle.withInput(value);
        List<Object> order = new ArrayList<>();
        for (SchemaIssue issue : Schemas.orderIssues(handle.validate(value).getIssues(), view)) order.add(issue.getPath());
        // Fields with no `order` come in name order, and a key the schema does not describe last.
        assertEquals(List.of(List.of("age"), List.of("id"), List.of("name"), List.of("tags"), List.of("extra")), order);
    }

    @Test
    void saysWhatChangesWithTheRules() {
        Schemas schemas = schemas();
        SchemaHandle handle = schemas.get("signUp");
        assertEquals("s1", handle.getHash());
        assertNull(schemas.get("missing").getHash());
        assertFalse(handle.getVersion().isEmpty());
        assertEquals(handle.getVersion(), schemas.get("signUp").getVersion());
        assertEquals(RenderAs.DATE, handle.field("checkIn").getRenderAs());
    }

    @Test
    void theCliReadsConstraintsAsAFormDoes() {
        String datafile = "{\"schemaVersion\":\"4\",\"revision\":\"1\",\"segments\":{},\"features\":{},\"variables\":{},\"schemas\":" + SCHEMAS + "}";
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile).logLevel(FeaturevisorLogLevel.FATAL));
        List<Map<String, Object>> found = new CliSchemaSpecValidator().constraints(f, "signUp", map(),
            List.of(List.of("name"), List.of("age"), List.of("id"), List.of("tags", 0), List.of()));
        assertEquals(map("required", true, "minLength", 2), found.get(0));
        // A number with no exclusive bound or multiple has no step, and an integer's is 1.
        assertEquals(map("min", 18), found.get(1));
        assertEquals(map("step", 1), found.get(2));
        assertEquals(map(), found.get(3));
        // An object lists its fields' constraints, and has none of its own.
        assertEquals(map(), found.get(4));
        IllegalArgumentException notAList = assertThrows(IllegalArgumentException.class,
            () -> new CliSchemaSpecValidator().constraints(f, "signUp", map(), List.of("name")));
        assertTrue(notAList.getMessage().contains("is a list"));
    }

    private static String datafileOf(String revision, String schemas) {
        return "{\"schemaVersion\":\"4\",\"revision\":\"" + revision + "\",\"segments\":{},\"features\":{},\"variables\":{},\"schemas\":" + schemas + "}";
    }

    @Test
    void aNewDatafileChangesHowAHandleReadsWhatItIsGiven() {
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafileOf("1", "{\"name\":{\"hash\":\"a\",\"type\":\"string\"}}")).logLevel(FeaturevisorLogLevel.FATAL));
        Schemas schemas = Schemas.create(f);
        SchemaHandle handle = schemas.get("name");
        assertEquals(" Ada ", handle.parse(" Ada "));
        // The same handle reads a schema that trims once the datafile has one, and again as it was after another.
        f.setDatafile(datafileOf("2", "{\"name\":{\"hash\":\"b\",\"type\":\"string\",\"trim\":true}}"));
        assertEquals("Ada", handle.parse(" Ada "));
        f.setDatafile(datafileOf("3", "{\"name\":{\"hash\":\"c\",\"type\":\"string\"}}"));
        assertEquals(" Ada ", handle.parse(" Ada "));
    }

    @Test
    void choicesWrittenAsConstantsAndNullableListsAreReadByTheirKind() {
        String schemas = "{\"form\":{\"hash\":\"f\",\"type\":\"object\",\"properties\":{"
            + "\"level\":{\"oneOf\":[{\"const\":1},{\"const\":2}]},"
            + "\"extras\":{\"oneOf\":[{\"type\":\"array\",\"items\":{\"type\":\"string\"}},{\"const\":null}]},"
            + "\"loop\":{\"schema\":\"loop\"}}},"
            + "\"loop\":{\"hash\":\"l\",\"oneOf\":[{\"schema\":\"loop\"},{\"const\":null}]}}";
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafileOf("1", schemas)).logLevel(FeaturevisorLogLevel.FATAL));
        Map<String, List<String>> data = new LinkedHashMap<>();
        data.put("level", List.of("2"));
        data.put("extras", List.of("a", "b"));
        data.put("loop", List.of("1"));
        // Numbers as constants are numbers, a nullable list by its name twice fills both, and a schema that comes back to itself ends.
        assertEquals(map("level", 2L, "extras", List.of("a", "b"), "loop", "1"), Schemas.create(f).get("form").fromFormData(data));
    }

    @Test
    void aFormatThatIsNullFailsClosedLikeAnyOtherName() {
        List<String> codes = new ArrayList<>();
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafileOf("1", "{\"email\":{\"hash\":\"e\",\"type\":\"string\",\"format\":null}}"))
            .logLevel(FeaturevisorLogLevel.ERROR).onDiagnostic(diagnostic -> codes.add(diagnostic.getCode())));
        SchemaResult result = Schemas.create(f).validate("email", "user-1@example.com");
        assertEquals("refineError", result.getIssues().get(0).getCode());
        assertEquals(List.of("schema_keyword_unsupported"), codes);
    }

    @Test
    void aPathThatLeadsBackToWhereItStartedNamesNoField() {
        String schemas = "{\"root\":{\"hash\":\"r\",\"type\":\"object\",\"properties\":{\"x\":{\"schema\":\"a\"}}},"
            + "\"a\":{\"hash\":\"a\",\"oneOf\":[{\"schema\":\"a\"},{\"const\":null}]}}";
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafileOf("1", schemas)).logLevel(FeaturevisorLogLevel.FATAL));
        SchemaResult result = Schemas.create(f).get("root").field("x.y").validate(1);
        assertEquals("schemaNotFound", result.getIssues().get(0).getCode());
    }

    @Test
    void aOneOfThatIsABranchOfItselfEnds() {
        String schemas = "{\"loop\":{\"hash\":\"l\",\"oneOf\":[{\"schema\":\"loop\"},"
            + "{\"type\":\"object\",\"properties\":{\"k\":{\"const\":\"a\"}}}]}}";
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafileOf("1", schemas)).logLevel(FeaturevisorLogLevel.FATAL));
        Schemas s = Schemas.create(f);
        // It has no variants, and the branch that leads back fails closed, so it ends.
        assertFalse(s.get("loop").validate(map("k", "a")).isValid());
        assertEquals(List.of(), s.get("loop").withInput(map("k", "a")).getFields());
    }

    @Test
    void aValueNestedTwentyThousandLevelsDeepDoesNotRunTheStackOut() {
        String schemas = "{\"s\":{\"hash\":\"s\",\"type\":\"array\",\"uniqueItems\":true}}";
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafileOf("1", schemas)).logLevel(FeaturevisorLogLevel.FATAL));
        List<Object> deep = new ArrayList<>();
        for (int level = 0; level < 20_000; level++) deep = new ArrayList<>(List.of(deep));
        SchemaResult result = Schemas.create(f).get("s").validate(List.of(deep, deep));
        assertEquals("uniqueItems", result.getIssues().get(0).getCode());
    }

    @Test
    void aTitleOfWhiteSpaceIsNoTitle() {
        assertEquals("Value at \"n\" must be an integer (got string).", titled("\" \\u00A0\"", "n"));
    }

    private static String titled(String title, String field) {
        String schemas = "{\"s\":{\"hash\":\"s\",\"type\":\"object\",\"properties\":{\"n\":{\"type\":\"integer\",\"annotations\":{\"title\":" + title + "}}}}}";
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafileOf("1", schemas)).logLevel(FeaturevisorLogLevel.FATAL));
        return Schemas.create(f).validate("s", map(field, "x")).getIssues().get(0).getMessage();
    }

    @Test
    void aValueAMillionLevelsDeepFailsClosedWithAnIssue() {
        Schemas s = schemas();
        Object deep = new ArrayList<>();
        for (int level = 0; level < 1_000_000; level++) {
            List<Object> wrapper = new ArrayList<>(1);
            wrapper.add(deep);
            deep = wrapper;
        }
        SchemaResult result = s.validate("plain", map("name", deep));
        assertEquals("refineError", result.getIssues().get(0).getCode());
        assertFalse(result.isValid());
    }

    @Test
    void twoKeysThatReadAlikeFailClosedInsteadOfCollidingSilently() {
        Map<Object, Object> value = new LinkedHashMap<>();
        value.put(1, "a");
        value.put("1", "b");
        assertEquals("refineError", schemas().validate("plain", value).getIssues().get(0).getCode());
    }

    @Test
    void referencesOneTwentyEightDeepValidateOnASmallStack() throws Exception {
        String schemas = "{\"tree\":{\"hash\":\"t\",\"type\":\"object\",\"properties\":{\"child\":{\"schema\":\"tree\"},\"name\":{\"type\":\"string\"}}}}";
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafileOf("1", schemas)).logLevel(FeaturevisorLogLevel.FATAL));
        Schemas s = Schemas.create(f);
        Map<String, Object> tree = map("name", "leaf");
        for (int level = 1; level < 128; level++) tree = map("child", tree);
        Map<String, Object> value = tree;
        boolean[] valid = new boolean[1];
        Throwable[] failure = new Throwable[1];
        Thread small = new Thread(null, () -> {
            try {
                valid[0] = s.isValid("tree", value);
            } catch (Throwable thrown) {
                failure[0] = thrown;
            }
        }, "small", 320 * 1024);
        small.start();
        small.join();
        assertNull(failure[0]);
        assertTrue(valid[0]);
    }

    @Test
    void aLongLivedHandleKeepsABoundedNumberOfFieldHandles() throws Exception {
        Schemas s = schemas();
        SchemaHandle handle = s.get("signUp");
        List<Object> rows = new ArrayList<>();
        for (int row = 0; row < 10000; row++) rows.add(map("n", 1));
        for (int row = 0; row < 10000; row++) handle.field("tags." + row);
        java.lang.reflect.Field field = SchemaHandle.class.getDeclaredField("handles");
        field.setAccessible(true);
        assertTrue(((Map<?, ?>) field.get(handle)).size() <= 4096);
    }

    @Test
    void theSetOfPatternsAndOfReportsStartAgainAtTheirBounds() {
        for (int index = 0; index < 5000; index++) Patterns.compile("^a" + index + "$");
        assertTrue(Patterns.cached() <= Patterns.MAX_CACHED);
        assertTrue(Patterns.compile("^b$").matcher("b").find());
        assertTrue(Patterns.cached() > 0);
    }
}

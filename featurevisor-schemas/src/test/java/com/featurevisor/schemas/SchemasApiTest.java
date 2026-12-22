package com.featurevisor.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.featurevisor.sdk.Featurevisor;
import com.featurevisor.sdk.FeaturevisorLogLevel;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** What a consumer sends and receives: the JSON shape, flattening any issues, typed parse and form bodies. */
class SchemasApiTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static Schemas schemas() throws Exception {
        try (InputStream stream = SchemasApiTest.class.getResourceAsStream("/conformance/schemas-datafile.json")) {
            JsonNode fixture = JSON.readTree(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            return Schemas.create(Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
                .datafileString(JSON.writeValueAsString(fixture.get("datafile"))).logLevel(FeaturevisorLogLevel.FATAL)));
        }
    }

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) map.put((String) pairs[index], pairs[index + 1]);
        return map;
    }

    private static JsonNode json(Object value) throws Exception {
        return JSON.readTree(JSON.writeValueAsString(value));
    }

    @Test
    void writesJavaScriptsShapeForAFailingSignUp() throws Exception {
        SchemaHandle signUp = schemas().get("signUp");
        ValidationResult result = signUp.validate(map("accountType", "business", "displayName", "A"));
        assertEquals(JSON.readTree("{\"formErrors\":[],\"fieldErrors\":{"
            + "\"taxId\":[\"VAT number is required.\"],\"displayName\":[\"Use at least 2 characters\"]}}"),
            json(result.flatten()).deepCopy());
        for (SchemaIssue each : result.getIssues()) {
            JsonNode issue = json(each);
            List<String> names = new ArrayList<>();
            issue.fieldNames().forEachRemaining(names::add);
            assertEquals(each.getMutation() == null ? List.of("message", "path", "code", "params", "schema")
                : List.of("message", "path", "code", "params", "schema", "mutation"), names);
            assertEquals("signUp", issue.get("schema").asText());
        }
        // An issue no mutation set has no mutation member.
        assertTrue(json(SchemaIssue.of(List.of("email"), "taken", "That email is registered")).get("mutation") == null);
        assertEquals(JSON.readTree("{\"message\":\"m\",\"path\":[\"email\"],\"code\":\"taken\",\"params\":{},\"schema\":\"\"}"),
            json(SchemaIssue.of(List.of("email"), "taken", "m")));
        assertEquals(JSON.readTree("{\"required\":true,\"minLength\":2,\"maxLength\":40}"),
            json(signUp.field("displayName").getConstraints()));
        assertEquals(JSON.readTree("{}"), json(signUp.field("newsletter").getConstraints()));
        assertEquals(JSON.readTree("[{\"value\":\"personal\",\"title\":\"Personal\"},{\"value\":\"business\",\"title\":\"Business\"}]"),
            json(signUp.field("accountType").getOptions()));
        assertEquals(JSON.readTree("{\"required\":[\"accountType\",\"displayName\"],\"missing\":[\"accountType\",\"displayName\"]}"),
            json(signUp.withInput(map()).getProgress()));
    }

    @Test
    void flattensAndOrdersAnyListOfIssues() throws Exception {
        SchemaHandle signUp = schemas().get("signUp");
        List<SchemaIssue> all = new ArrayList<>(signUp.validate(map("accountType", "personal", "displayName", "A")).getIssues());
        all.add(0, SchemaIssue.of(List.of("taxId"), IssueCode.REQUIRED, "Needed"));
        all.add(SchemaIssue.of(List.of(), "taken", "Whole"));
        FlattenedIssues flat = Schemas.flatten(Schemas.orderIssues(all, signUp));
        assertEquals(List.of("Whole"), flat.getFormErrors());
        assertEquals(List.of("displayName", "taxId"), new ArrayList<>(flat.getFieldErrors().keySet()));
        assertEquals(flat, Schemas.flatten(Schemas.orderIssues(all, signUp)));
        assertEquals(flat.hashCode(), Schemas.flatten(Schemas.orderIssues(all, signUp)).hashCode());
        assertEquals(json(flat), JSON.readTree(flat.toString()));
        assertEquals("required", IssueCode.REQUIRED);
    }

    public static final class SignUp {
        public String accountType;
        public String displayName;
        public String taxId;
        public Boolean newsletter;
    }

    @Test
    void parsesIntoTheApplicationsOwnClass() throws Exception {
        Schemas s = schemas();
        // An empty tax id is blank, so the rules change the value to a map, and the class is still what comes back.
        SignUp in = s.parse("signUp", map("accountType", "personal", "displayName", "Ada", "taxId", ""), SignUp.class);
        assertEquals("Ada", in.displayName);
        assertEquals(null, in.taxId);
        SignUp again = s.get("signUp").parse(map("accountType", "personal", "displayName", "Ada", "taxId", "x", "newsletter", true),
            SignUp.class);
        assertEquals(Boolean.TRUE, again.newsletter);
        Map<String, Object> typed = s.get("signUp").parse(map("accountType", "personal", "displayName", "Ada"),
            new TypeReference<Map<String, Object>>() {});
        assertEquals("Ada", typed.get("displayName"));
        assertThrows(SchemaValidationException.class, () -> s.parse("signUp", map("accountType", "personal"), SignUp.class));
    }

    @Test
    void readsFormDataAsFrameworksHandItOver() throws Exception {
        SchemaHandle signUp = schemas().get("signUp");
        Object expected = signUp.fromFormData(Map.of("displayName", List.of("Ada Lovelace"), "accountType", List.of("personal")));
        Map<String, String[]> parameters = new LinkedHashMap<>();
        parameters.put("displayName", new String[] {"Ada Lovelace"});
        parameters.put("accountType", new String[] {"personal"});
        assertEquals(Members.canonical(expected), Members.canonical(signUp.fromFormData(parameters)));
        assertEquals(Members.canonical(expected),
            Members.canonical(signUp.fromFormData("displayName=Ada+Lovelace&accountType=personal&other=%E2%9C%93&bad=%zz")));
        assertEquals("Ada ✓", ((Map<?, ?>) signUp.fromFormData("displayName=Ada%20%E2%9C%93")).get("displayName"));
    }

    @Test
    void unknownKeysLeaveNothingBehind() throws Exception {
        Schemas s = schemas();
        for (int index = 0; index < 3000; index++) {
            String key = "missing" + index;
            SchemaHandle handle = s.get(key);
            assertNotSame(handle, s.get(key));
            assertEquals(false, handle.validate(map()).isValid());
            handle.getConstraints();
            handle.field("a.b").getOptions();
            handle.withInput(map()).getProgress();
            s.get(key, new HandleOptions()).validate(map());
        }
        assertEquals(0, size(s, "handles"));
        Object store = field(s, "store");
        assertEquals(0, size(store, "facts"));
        assertTrue(size(store, "reported") <= 1024);
    }

    private static Object field(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    private static int size(Object owner, String name) throws Exception {
        return ((java.util.Collection<?>) wrap(field(owner, name))).size();
    }

    private static Object wrap(Object value) {
        return value instanceof Map ? ((Map<?, ?>) value).keySet() : value;
    }
}

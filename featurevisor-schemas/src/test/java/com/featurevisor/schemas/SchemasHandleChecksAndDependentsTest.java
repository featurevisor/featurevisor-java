package com.featurevisor.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.featurevisor.sdk.Featurevisor;
import com.featurevisor.sdk.FeaturevisorLogLevel;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** The checks a field's handle runs, and the dependents of a group, a list, a row and what is around a field. */
class SchemasHandleChecksAndDependentsTest {
    private static final String CONTACTS = "{\"contacts\":{\"hash\":\"con1\",\"type\":\"object\",\"properties\":{"
        + "\"contact\":{\"type\":\"string\"},\"summary\":{\"type\":\"string\"},"
        + "\"notifications\":{\"type\":\"object\",\"properties\":{\"sms\":{\"type\":\"boolean\"},\"phone\":{\"type\":\"string\"}},"
        + "\"mutations\":[{\"key\":\"smsOn\",\"conditions\":[{\"input\":\"sms\",\"operator\":\"equals\",\"value\":true}],"
        + "\"operations\":[{\"op\":\"appendUnique\",\"path\":[\"required\"],\"value\":\"phone\"}]}]},"
        + "\"invites\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"},\"email\":{\"type\":\"string\"}},"
        + "\"mutations\":[{\"key\":\"named\",\"conditions\":[{\"input\":\"name\",\"operator\":\"exists\"}],"
        + "\"operations\":[{\"op\":\"appendUnique\",\"path\":[\"required\"],\"value\":\"email\"}]}]}},"
        + "\"emergencyContacts\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"primary\":{\"type\":\"boolean\"}}}},"
        + "\"lines\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"qty\":{\"type\":\"number\"}}}}},"
        + "\"mutations\":[{\"key\":\"smsContact\",\"conditions\":[{\"input\":\"notifications.sms\",\"operator\":\"equals\",\"value\":true}],"
        + "\"operations\":[{\"op\":\"appendUnique\",\"path\":[\"required\"],\"value\":\"contact\"}]}]}}";

    private static Schemas schemas(String json) {
        return Schemas.create(Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString("{\"schemaVersion\":\"4\",\"revision\":\"1\",\"segments\":{},\"features\":{},\"variables\":{},\"schemas\":" + json + "}")
            .logLevel(FeaturevisorLogLevel.FATAL)));
    }

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) map.put((String) pairs[index], pairs[index + 1]);
        return map;
    }

    private static SchemaHandle handle() {
        return schemas(CONTACTS).get("contacts", new HandleOptions().refine(
            Refinement.of("uniqueEmail", "invites[].email", (value, info) -> true).reads("invites[].email"),
            Refinement.of("summaryFits", "summary", (value, info) -> true).reads("invites[].email"),
            Refinement.of("onePrimary", "emergencyContacts", (value, info) -> ((List<?>) value).stream()
                .filter(row -> Boolean.TRUE.equals(((Map<?, ?>) row).get("primary"))).count() == 1).reads("emergencyContacts[].primary"),
            Refinement.of("rowFits", "emergencyContacts[]", (value, info) -> ((Map<?, ?>) value).get("primary") != null)
                .reads("emergencyContacts[].primary"),
            Refinement.of("needsContact", "emergencyContacts", (value, info) -> false).reads("contact"),
            Refinement.of("linesFit", "summary", (value, info) -> true).reads("lines")));
    }

    private static List<String> codes(SchemaResult result) {
        return result.getIssues() == null ? List.of() : result.getIssues().stream().map(SchemaIssue::getCode).collect(Collectors.toList());
    }

    @Test
    void aFieldsHandleRunsACheckThatReadsOnlyInsideTheField() {
        SchemaHandle list = handle().field("emergencyContacts");
        assertEquals(List.of("refine"), codes(list.validate(List.of(map("primary", true), map("primary", true)))));
        assertTrue(codes(list.validate(List.of(map("primary", true)))).isEmpty());
        // A row's handle does not hold the other rows that a read of `[]` names, so it runs none of them.
        assertTrue(codes(handle().field("emergencyContacts.1").validate(map())).isEmpty());
    }

    @Test
    void dependentsOfAGroupAListAndARowAreWhatReadsInsideThem() {
        SchemaHandle handle = handle();
        // The check on the emergency contacts reads `contact`, so it waits while that one is required and missing.
        assertEquals(List.of("contact", "notifications.phone", "emergencyContacts"), handle.getDependents("notifications.sms"));
        assertEquals(List.of("contact", "emergencyContacts"), handle.getDependents("notifications"));
        assertEquals(List.of("notifications.sms"), handle.getDependents("notifications.phone"));
        // The unique email check names every row, so it stays for a row, and goes for the list.
        assertEquals(List.of("summary"), handle.getDependents("invites"));
        assertEquals(List.of("invites[].email", "summary"), handle.getDependents("invites.0"));
        // A name makes its row's email required, which the checks that read every email wait for.
        assertEquals(List.of("invites.1.email", "invites[].email", "summary"), handle.getDependents("invites.1.name"));
        assertEquals(List.of(), handle.getDependents("nothing.here"));
    }

    @Test
    void aCheckThatReadsAListIsADependentOfWhatIsInsideIt() {
        assertEquals(List.of("summary"), handle().getDependents("lines.0.qty"));
    }

    @Test
    void whatReadsAroundAFieldIsADependentNearestFirst() {
        String form = "{\"form\":{\"hash\":\"a1\",\"type\":\"object\",\"properties\":{\"total\":{\"type\":\"string\"},\"gift\":{\"type\":\"string\"},"
            + "\"lines\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"qty\":{\"type\":\"number\"}}}},"
            + "\"other\":{\"type\":\"object\",\"properties\":{\"street\":{\"type\":\"string\"},\"city\":{\"type\":\"string\"}}}},"
            + "\"issues\":[{\"key\":\"total\",\"conditions\":[{\"input\":\"lines\",\"operator\":\"exists\"}],\"path\":\"total\",\"message\":\"No\"},"
            + "{\"key\":\"gift\",\"conditions\":[{\"input\":\"other\",\"operator\":\"exists\"}],\"path\":\"gift\",\"message\":\"No\"}]}}";
        SchemaHandle handle = schemas(form).get("form");
        assertEquals(List.of("total"), handle.getDependents("lines.0.qty"));
        assertEquals(List.of("other.street", "gift"), handle.getDependents("other.city"));
        assertEquals(List.of(), handle.getDependents("total"));
    }

    @Test
    void theFieldsOfARequiredGroupDoNotListEachOtherUnlessTheRequirementCanChange() {
        String group = "{\"type\":\"object\",\"properties\":{\"street\":{\"type\":\"string\"},\"city\":{\"type\":\"string\"}}}";
        String body = "\"hash\":\"r1\",\"type\":\"object\",\"properties\":{\"note\":{\"type\":\"string\"},\"billing\":" + group
            + ",\"maybe\":{\"oneOf\":[" + group + ",{\"const\":null}]}}";
        String drop = ",\"mutations\":[{\"key\":\"drop\",\"conditions\":[{\"input\":\"note\",\"operator\":\"exists\"}],"
            + "\"operations\":[{\"op\":\"remove\",\"path\":[\"required\"]}]}]";
        Schemas s = schemas("{\"required\":{" + body + ",\"required\":[\"billing\"]},"
            + "\"nullable\":{" + body + ",\"required\":[\"billing\",\"maybe\"]},"
            + "\"changed\":{" + body + ",\"required\":[\"billing\"]" + drop + "}}");
        assertEquals(List.of(), s.get("required").getDependents("billing.street"));
        // An optional one still lists them, as does a required one that can be null.
        assertEquals(List.of("maybe.city"), s.get("required").getDependents("maybe.street"));
        assertEquals(List.of("maybe.city"), s.get("nullable").getDependents("maybe.street"));
        assertEquals(List.of("billing.city"), s.get("changed").getDependents("billing.street"));
    }
}

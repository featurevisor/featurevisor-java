package com.featurevisor.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.featurevisor.sdk.Featurevisor;
import com.featurevisor.sdk.FeaturevisorLogLevel;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * conformance/schemas-datafile.json: a datafile the CLI built, with conditions
 * as JSON text, against what the JavaScript package answers for it, messages
 * and handle members included.
 */
class BuiltDatafileTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static JsonNode fixture() throws Exception {
        try (InputStream stream = BuiltDatafileTest.class.getResourceAsStream("/conformance/schemas-datafile.json")) {
            return JSON.readTree(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static Featurevisor instance(Map<String, Object> context) throws Exception {
        return Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(JSON.writeValueAsString(fixture().get("datafile")))
            .context(context)
            .logLevel(FeaturevisorLogLevel.FATAL));
    }

    @Test
    void isTheVersionThisRunnerKnows() throws Exception {
        JsonNode fixture = fixture();
        assertEquals("featurevisor.schemas-datafile", fixture.get("kind").asText());
        assertEquals(1, fixture.get("schemaVersion").asInt());
    }

    @Test
    @SuppressWarnings("unchecked")
    void validatesAsJavaScriptDoes() throws Exception {
        JsonNode expected = fixture();
        for (JsonNode testCase : expected.get("cases")) {
            Map<String, Object> context = JSON.convertValue(testCase.get("context"), Map.class);
            Schemas schemas = Schemas.create(instance(context));
            String schema = testCase.get("schema").asText();
            SchemaResult result = schemas.validate(schema, JSON.convertValue(testCase.get("value"), Object.class));
            List<Object> actual = new ArrayList<>();
            for (SchemaIssue issue : result.getIssues()) {
                Map<String, Object> plain = new LinkedHashMap<>();
                plain.put("message", issue.getMessage());
                plain.put("path", issue.getPath());
                plain.put("code", issue.getCode());
                plain.put("params", issue.getParams());
                plain.put("schema", issue.getSchema());
                if (issue.getMutation() != null) plain.put("mutation", issue.getMutation());
                actual.add(plain);
            }
            assertEquals(Members.canonical(testCase.get("issues")), Members.canonical(actual), schema + " " + testCase.get("value") + " " + context);
        }
    }

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) map.put((String) pairs[index], pairs[index + 1]);
        return map;
    }

    /** A handle's members as the fixture records them. */
    private static Map<String, Object> describe(SchemaHandle handle) {
        Map<String, Object> described = new LinkedHashMap<>();
        described.put("path", handle.getPath());
        described.put("fieldKeys", handle.getFieldKeys());
        described.put("constraints", Members.constraintsOf(handle));
        described.put("options", Members.optionsOf(handle));
        described.put("renderAs", handle.getRenderAs() == null ? null : handle.getRenderAs().getValue());
        described.put("reads", handle.getReads());
        described.put("annotations", handle.getAnnotations());
        described.put("hash", handle.getHash());
        described.put("excluded", handle.isExcluded());
        described.put("startingValues", handle.startingValues());
        described.put("payload", handle.getPayload());
        Map<String, Object> dependents = new LinkedHashMap<>();
        for (String read : handle.getReads()) dependents.put(read, handle.getDependents(read));
        described.put("dependents", dependents);
        described.put("progress", Members.progress(handle.getProgress()));
        return described;
    }

    @Test
    void describesFieldsAsJavaScriptDoes() throws Exception {
        JsonNode expected = fixture().get("members");
        Schemas s = Schemas.create(instance(Map.of()));
        SchemaHandle signUp = s.get("signUp");
        SchemaHandle business = signUp.withInput(map("accountType", "business"));
        SchemaHandle order = s.get("order");
        SchemaHandle dutchOrder = order.withInput(map("country", "nl", "payment", "giftCard"), map("country", "nl", "depositLimit", 500));
        SchemaHandle bank = s.get("payment").withInput(map("method", "bank", "amount", 5000, "cardToken", "a"));
        SchemaHandle moving = s.get("household").withInput(map("moving", true));
        SchemaHandle membership = s.get("membership").withInput(map("accountType", "personal", "companyName", "Acme",
            "nickname", "", "seats", null, "password", "", "billing", map("city", 5), "guests", List.of(map("email", " "))));
        SchemaHandle memberBusiness = s.get("membership").withInput(map("accountType", "business", "companyName", " Acme ",
            "nickname", "  ", "billing", map("country", "nl"), "guests", List.of(map("email", " "))));
        SchemaHandle booking = s.get("booking");
        SchemaHandle bookingStreet = booking.withInput(map("street", "Markt", "guests", List.of(map("idType", "passport"), map())));
        Map<String, SchemaHandle> handles = new LinkedHashMap<>();
        handles.put("signUp", signUp);
        handles.put("accountType", signUp.field("accountType"));
        handles.put("displayName", signUp.field("displayName"));
        handles.put("taxId", signUp.field("taxId"));
        handles.put("businessTaxId", business.field("taxId"));
        handles.put("newsletter", signUp.field("newsletter"));
        handles.put("businessNewsletter", business.field("newsletter"));
        handles.put("business", business);
        handles.put("checkout", s.get("checkout"));
        handles.put("register", s.get("register"));
        handles.put("profile", s.get("profile"));
        handles.put("delivery", s.get("delivery"));
        handles.put("deliveryExpress", s.get("delivery").withInput(map("country", "nl", "express", true)));
        handles.put("payment", s.get("payment"));
        handles.put("paymentIban", s.get("payment").field("iban"));
        handles.put("paymentBank", bank);
        handles.put("paymentBankMethod", bank.field("method"));
        handles.put("household", s.get("household"));
        handles.put("householdHoliday", s.get("household").field("holiday"));
        handles.put("householdMoving", moving);
        handles.put("membership", membership);
        handles.put("membershipCompany", membership.field("companyName"));
        handles.put("membershipBusiness", memberBusiness);
        handles.put("membershipBusinessCompany", memberBusiness.field("companyName"));
        handles.put("membershipGuest", memberBusiness.field("guests.0"));
        handles.put("membershipBusinessBilling", memberBusiness.field("billing").withInput(map("country", "nl", "city", 5)));
        handles.put("membershipBilling", s.get("membership").field("billing").withInput(map("city", 5)));
        handles.put("booking", booking);
        handles.put("bookingCheckIn", booking.field("checkIn"));
        handles.put("bookingStreet", bookingStreet);
        handles.put("bookingStreetCity", bookingStreet.field("city"));
        handles.put("bookingStreetGuest", bookingStreet.field("guests.0"));
        handles.put("subscription", s.get("subscription"));
        handles.put("subscriptionReader", s.get("subscription").field("readers[]"));
        handles.put("subscriptionNotify", s.get("subscription").field("notify"));
        handles.put("order", order);
        handles.put("dutchOrder", dutchOrder);
        handles.put("dutchOrderKind", dutchOrder.field("documentKind"));
        handles.put("orderInNl", Schemas.create(instance(map("country", "nl"))).get("order"));
        // Every member the fixture records is checked, and the fixture records every handle.
        assertEquals(Members.canonical(names(expected)), Members.canonical(new ArrayList<>(handles.keySet())));
        for (Map.Entry<String, SchemaHandle> entry : handles.entrySet()) {
            Map<String, Object> described = describe(entry.getValue());
            JsonNode wanted = expected.get(entry.getKey());
            for (String member : names(wanted)) {
                assertEquals(Members.canonical(wanted.get(member)), Members.canonical(described.get(member)), entry.getKey() + " " + member);
            }
        }
    }

    private static List<String> names(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    @Test
    @SuppressWarnings("unchecked")
    void startsAFormAsJavaScriptDoes() throws Exception {
        for (JsonNode start : fixture().get("starts")) {
            Schemas schemas = Schemas.create(instance(Map.of()));
            Object saved = start.has("saved") ? JSON.convertValue(start.get("saved"), Object.class) : null;
            Object copy = canonicalCopy(saved);
            Map<String, Object> context = JSON.convertValue(start.get("context"), Map.class);
            Object started = schemas.get(start.get("schema").asText()).startingValues(saved, context);
            assertEquals(Members.canonical(start.get("startingValues")), Members.canonical(started), start.toString());
            // What it is given stays as it was.
            assertEquals(Members.canonical(copy), Members.canonical(saved));
        }
    }

    private static Object canonicalCopy(Object value) {
        return value == null ? null : JSON.convertValue(JSON.valueToTree(value), Object.class);
    }

    @Test
    void readsFieldPathsAsJavaScriptDoes() throws Exception {
        Schemas schemas = Schemas.create(instance(Map.of()));
        for (JsonNode wanted : fixture().get("paths")) {
            SchemaHandle field = schemas.get(wanted.get("schema").asText()).field(wanted.get("field").asText());
            assertEquals(wanted.get("path").asText(), field.getPath(), wanted.toString());
            assertEquals(wanted.get("name").asText(), field.getName(), wanted.toString());
        }
    }

    @Test
    void readsFormDataAsJavaScriptDoes() throws Exception {
        for (JsonNode form : fixture().get("forms")) {
            Schemas schemas = Schemas.create(instance(Map.of()));
            Map<String, List<String>> data = new LinkedHashMap<>();
            for (JsonNode pair : form.get("data")) data.computeIfAbsent(pair.get(0).asText(), name -> new ArrayList<>()).add(pair.get(1).asText());
            Object read = schemas.get(form.get("schema").asText()).fromFormData(data);
            assertEquals(Members.canonical(form.get("value")), Members.canonical(read), form.toString());
        }
    }

    @Test
    void readsARawBodyAndPairsAsJavaScriptDoes() throws Exception {
        for (JsonNode form : fixture().get("forms")) {
            Schemas schemas = Schemas.create(instance(Map.of()));
            SchemaHandle handle = schemas.get(form.get("schema").asText());
            assertEquals(Members.canonical(form.get("value")), Members.canonical(handle.fromFormData(form.get("body").asText())), form.toString());
            List<Map.Entry<String, String>> pairs = new ArrayList<>();
            for (JsonNode pair : form.get("data")) pairs.add(new java.util.AbstractMap.SimpleEntry<>(pair.get(0).asText(), pair.get(1).asText()));
            assertEquals(Members.canonical(form.get("value")), Members.canonical(handle.fromFormData(pairs)), form.toString());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void writesIssuesAndFlattensThemAsJavaScriptDoes() throws Exception {
        for (JsonNode testCase : fixture().get("cases")) {
            Map<String, Object> context = JSON.convertValue(testCase.get("context"), Map.class);
            Schemas schemas = Schemas.create(instance(context));
            SchemaResult result = schemas.validate(testCase.get("schema").asText(), JSON.convertValue(testCase.get("value"), Object.class));
            assertEquals(Members.canonical(testCase.get("issues")), Members.canonical(JSON.convertValue(result.getIssues(), Object.class)), testCase.toString());
            assertEquals(Members.canonical(testCase.get("flattened")), Members.canonical(JSON.convertValue(result.getFlattened(), Object.class)), testCase.toString());
            // A result is {"value"} when it passes and {"issues"} when it fails, and nothing else.
            JsonNode written = JSON.valueToTree(result);
            assertEquals(result.isValid() ? List.of("value") : List.of("issues"), names(written));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void mergesAServersOwnIssuesAsJavaScriptDoes() throws Exception {
        for (JsonNode merged : fixture().get("merged")) {
            Schemas schemas = Schemas.create(instance(Map.of()));
            SchemaHandle handle = schemas.get(merged.get("schema").asText());
            // The server's own issues come first, so they keep their place beside the ones at the same field.
            List<SchemaIssue> all = new ArrayList<>();
            for (JsonNode extra : merged.get("extra")) {
                all.add(SchemaIssue.of(JSON.convertValue(extra.get("path"), List.class), extra.get("code").asText(), extra.get("message").asText()));
            }
            all.addAll(handle.validate(JSON.convertValue(merged.get("value"), Object.class)).getIssues());
            List<SchemaIssue> ordered = Schemas.orderIssues(all, handle);
            List<Object> pairs = new ArrayList<>();
            for (SchemaIssue issue : ordered) pairs.add(List.of(issue.getPath(), issue.getCode()));
            assertEquals(Members.canonical(merged.get("ordered")), Members.canonical(pairs), merged.toString());
            assertEquals(Members.canonical(merged.get("flattened")), Members.canonical(JSON.convertValue(Schemas.flattenIssues(ordered), Object.class)), merged.toString());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void judgesAnIndexFarPastTheEndAlone() throws Exception {
        for (JsonNode far : fixture().get("farIndexes")) {
            Schemas schemas = Schemas.create(instance(Map.of()));
            SchemaHandle view = schemas.get(far.get("schema").asText()).withInput(JSON.convertValue(far.get("input"), Object.class));
            SchemaResult result = view.field(far.get("field").asText()).validate(JSON.convertValue(far.get("value"), Object.class));
            assertEquals(Members.canonical(far.get("issues")), Members.canonical(JSON.convertValue(result.getIssues(), Object.class)), far.toString());
        }
    }

    @Test
    void translatesTheLastStepOfTheWording() throws Exception {
        for (JsonNode translated : fixture().get("translations")) {
            Schemas schemas = Schemas.create(instance(Map.of()), new SchemasOptions()
                .translate((issue, info) -> issue.getCode().equals("required") ? null : issue.getCode() + "|" + issue.getMessage()));
            List<String> messages = new ArrayList<>();
            for (SchemaIssue issue : schemas.validate(translated.get("schema").asText(), JSON.convertValue(translated.get("value"), Object.class)).getIssues()) {
                messages.add(issue.getMessage());
            }
            assertEquals(Members.canonical(translated.get("messages")), Members.canonical(messages), translated.toString());
        }
    }

    @Test
    void readsEachDatafileSetWithTheSameRevision() throws Exception {
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(JSON.writeValueAsString(fixture().get("datafile"))).logLevel(FeaturevisorLogLevel.FATAL));
        Schemas schemas = Schemas.create(f);
        SchemaHandle kept = null;
        for (JsonNode update : fixture().get("updates")) {
            f.setDatafile(JSON.writeValueAsString(update.get("datafile")));
            if (kept == null) kept = schemas.get(update.get("schema").asText());
            List<Object> found = JSON.convertValue(kept.validate(JSON.convertValue(update.get("value"), Object.class)).getIssues(), List.class);
            assertEquals(Members.canonical(update.get("issues")), Members.canonical(found), update.toString());
        }
    }

    @Test
    void namesTheCodesAndKindsTheFixtureHas() throws Exception {
        java.util.Set<String> codes = new java.util.TreeSet<>();
        for (java.lang.reflect.Field field : IssueCode.class.getDeclaredFields()) {
            if (java.lang.reflect.Modifier.isPublic(field.getModifiers()) && field.getType() == String.class) codes.add((String) field.get(null));
        }
        java.util.Set<String> wantedCodes = new java.util.TreeSet<>();
        fixture().get("codes").get("issues").forEach(code -> wantedCodes.add(code.asText()));
        assertEquals(wantedCodes, codes);
        java.util.Set<String> kinds = new java.util.TreeSet<>();
        for (RenderAs kind : RenderAs.values()) kinds.add(kind.getValue());
        java.util.Set<String> wantedKinds = new java.util.TreeSet<>();
        fixture().get("codes").get("renderAs").forEach(kind -> wantedKinds.add(kind.asText()));
        assertEquals(wantedKinds, kinds);
    }

    private static Schemas schemasOf(JsonNode datafile, Map<String, Object> context) throws Exception {
        return Schemas.create(Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(JSON.writeValueAsString(datafile)).context(context).logLevel(FeaturevisorLogLevel.FATAL)));
    }

    @Test
    void runsTheEntriesAroundAFieldOfAView() throws Exception {
        JsonNode section = fixture().get("viewFields");
        Schemas schemas = schemasOf(fixture().get("datafile"), Map.of());
        for (JsonNode each : section) {
            SchemaHandle handle = schemas.get(each.get("schema").asText());
            if (each.has("input")) handle = handle.withInput(JSON.convertValue(each.get("input"), Object.class));
            SchemaResult result = handle.field(each.get("field").asText()).validate(JSON.convertValue(each.get("value"), Object.class));
            assertEquals(Members.canonical(each.get("issues")), Members.canonical(JSON.convertValue(result.getIssues(), Object.class)), each.toString());
        }
    }

    @Test
    void wordsAnOpenObjectsKeysByTheirOwnKey() throws Exception {
        JsonNode section = fixture().get("openKeys");
        Schemas schemas = schemasOf(section.get("datafile"), Map.of());
        for (JsonNode each : section.get("cases")) {
            SchemaHandle handle = schemas.get(each.get("schema").asText());
            if (each.has("input")) handle = handle.withInput(JSON.convertValue(each.get("input"), Object.class));
            if (each.has("field")) handle = handle.field(each.get("field").asText());
            Object value = each.has("value") ? JSON.convertValue(each.get("value"), Object.class) : SchemaHandle.ABSENT;
            SchemaResult result = handle.validate(value);
            assertEquals(Members.canonical(each.get("issues")), Members.canonical(JSON.convertValue(result.getIssues(), Object.class)), each.toString());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void readsFormDataUnderTheMutationsThatApply() throws Exception {
        JsonNode section = fixture().get("formsUnderMutations");
        for (JsonNode each : section.get("cases")) {
            Map<String, Object> context = JSON.convertValue(each.get("context"), Map.class);
            Schemas schemas = schemasOf(section.get("datafile"), Map.of());
            SchemaHandle handle = schemas.get(each.get("schema").asText());
            assertEquals(Members.canonical(each.get("value")), Members.canonical(handle.fromFormData(each.get("body").asText(), context)), each.toString());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void readsAndValidatesFormsByTheValue() throws Exception {
        JsonNode section = fixture().get("byValue");
        for (JsonNode each : section.get("forms")) {
            Schemas schemas = schemasOf(section.get("datafile"), Map.of());
            SchemaHandle handle = schemas.get(each.get("schema").asText());
            if (each.has("input")) handle = handle.withInput(JSON.convertValue(each.get("input"), Object.class));
            Object read = handle.fromFormData(each.get("body").asText());
            assertEquals(Members.canonical(each.get("value")), Members.canonical(read), each.toString());
            SchemaResult result = schemas.get(each.get("schema").asText()).validate(read);
            assertEquals(Members.canonical(each.get("issues")), Members.canonical(JSON.convertValue(result.getIssues(), Object.class)), each.toString());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void describesFieldsByTheValue() throws Exception {
        JsonNode section = fixture().get("byValue");
        for (JsonNode each : section.get("fields")) {
            Map<String, Object> context = JSON.convertValue(each.get("context"), Map.class);
            Schemas schemas = schemasOf(section.get("datafile"), context);
            SchemaHandle handle = schemas.get(each.get("schema").asText());
            if (each.has("input")) handle = handle.withInput(JSON.convertValue(each.get("input"), Object.class));
            String field = each.get("field").asText();
            if (!field.isEmpty()) handle = handle.field(field);
            String at = each.toString();
            assertEquals(each.get("path").asText(), handle.getPath(), at);
            assertEquals(each.get("renderAs").isNull() ? null : each.get("renderAs").asText(),
                handle.getRenderAs() == null ? null : handle.getRenderAs().getValue(), at);
            assertEquals(Members.canonical(each.get("constraints")), Members.canonical(Members.constraintsOf(handle)), at + " constraints");
            assertEquals(Members.canonical(each.get("annotations")), Members.canonical(handle.getAnnotations()), at + " annotations");
            assertEquals(Members.canonical(each.get("reads")), Members.canonical(handle.getReads()), at + " reads");
            Map<String, Object> dependents = new LinkedHashMap<>();
            for (String read : handle.getReads()) dependents.put(read, handle.getDependents(read));
            assertEquals(Members.canonical(each.get("dependents")), Members.canonical(dependents), at + " dependents");
            assertEquals(Members.canonical(each.get("progress")), Members.canonical(Members.progress(handle.getProgress())), at + " progress");
            if (each.has("value")) {
                SchemaResult result = handle.validate(JSON.convertValue(each.get("value"), Object.class));
                assertEquals(Members.canonical(each.get("issues")), Members.canonical(JSON.convertValue(result.getIssues(), Object.class)), at + " issues");
            }
        }
    }

    @Test
    void listsTheDependentsOfAGroupAListAndARowByTheValue() throws Exception {
        JsonNode section = fixture().get("byValue");
        Schemas schemas = schemasOf(section.get("datafile"), Map.of());
        for (JsonNode each : section.get("dependents")) {
            String at = each.get("path").asText();
            assertEquals(Members.canonical(each.get("dependents")),
                Members.canonical(schemas.get(each.get("schema").asText()).getDependents(at)), each.toString());
        }
    }

    @Test
    void startsFromASavedRecordByTheValue() throws Exception {
        JsonNode section = fixture().get("byValue");
        Schemas schemas = schemasOf(section.get("datafile"), Map.of());
        for (JsonNode each : section.get("starts")) {
            Object saved = JSON.convertValue(each.get("saved"), Object.class);
            assertEquals(Members.canonical(each.get("startingValues")), Members.canonical(schemas.get(each.get("schema").asText()).startingValues(saved)), each.toString());
        }
    }

    @Test
    void followsADatafileThatKeepsItsRevision() throws Exception {
        JsonNode section = fixture().get("keptRevision");
        JsonNode steps = section.get("steps");
        Map<String, Object> context = JSON.convertValue(section.get("context"), Map.class);
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(JSON.writeValueAsString(steps.get(0).get("datafile"))).context(context).logLevel(FeaturevisorLogLevel.FATAL));
        Schemas schemas = Schemas.create(f);
        SchemaHandle handle = schemas.get(section.get("schema").asText());
        String before = handle.getVersion();
        for (JsonNode step : steps) {
            f.setDatafile(JSON.writeValueAsString(step.get("datafile")), true);
            String version = handle.getVersion();
            assertEquals(step.get("versionChanged").asBoolean(), !version.equals(before), step.toString());
            before = version;
            assertEquals(Members.canonical(step.get("constraints")), Members.canonical(Members.constraintsOf(handle)), step.toString());
            SchemaResult result = handle.validate(JSON.convertValue(section.get("value"), Object.class));
            assertEquals(Members.canonical(step.get("issues")), Members.canonical(JSON.convertValue(result.getIssues(), Object.class)), step.toString());
        }
    }

    @Test
    void runsChecksInCodeAsJavaScriptDoes() throws Exception {
        JsonNode section = fixture().get("checks");
        for (JsonNode each : section.get("cases")) {
            List<Object> asked = new ArrayList<>();
            HandleOptions options = new HandleOptions();
            for (JsonNode check : each.get("refine")) {
                String key = check.get("key").asText();
                String path = check.get("path").asText();
                JsonNode answer = check.get("answer");
                Refinement refinement = answer.isBoolean()
                    ? Refinement.of(key, path, (value, info) -> {
                        asked.add(Arrays.asList(key, value));
                        return answer.asBoolean();
                    })
                    : Refinement.withParams(key, path, (value, info) -> {
                        asked.add(Arrays.asList(key, value));
                        return CheckResult.fail(JSON.convertValue(answer.get("params"), new TypeReference<Map<String, Object>>() {}));
                    });
                if (check.has("reads")) refinement = refinement.reads(JSON.convertValue(check.get("reads"), String[].class));
                if (check.has("message")) refinement = refinement.message(check.get("message").asText());
                options.refine(refinement);
            }
            for (JsonNode source : each.get("optionSources")) {
                String key = source.get("key").asText();
                OptionSource option = OptionSource.of(key, source.get("path").asText());
                // One that says nothing of finding only searches.
                if (source.has("finds")) {
                    boolean finds = source.get("finds").asBoolean();
                    option = option.lookup((value, info) -> {
                        asked.add(Arrays.asList(key, value));
                        return finds ? "found" : null;
                    });
                } else {
                    option = option.search((query, info) -> List.of());
                }
                if (source.has("reads")) option = option.reads(JSON.convertValue(source.get("reads"), String[].class));
                if (source.has("message")) option = option.message(source.get("message").asText());
                options.optionSource(option);
            }
            SchemaHandle handle = schemasOf(section.get("datafile"), Map.of()).get(each.get("schema").asText(), options);
            SchemaHandle view = each.has("input") ? handle.withInput(JSON.convertValue(each.get("input"), Object.class)) : handle;
            SchemaHandle one = each.has("field") ? view.field(each.get("field").asText()) : view;
            SchemaResult result = one.validate(JSON.convertValue(each.get("value"), Object.class));
            String at = each.toString();
            assertEquals(Members.canonical(each.get("issues")), Members.canonical(JSON.convertValue(result.getIssues(), Object.class)), at + " issues");
            assertEquals(Members.unordered(JSON.convertValue(each.get("asked"), List.class)), Members.unordered(asked), at + " asked");
            assertEquals(Members.unordered(JSON.convertValue(each.get("reads"), List.class)), Members.unordered(new ArrayList<>(handle.getReads())), at + " reads");
            Map<String, Object> dependents = new LinkedHashMap<>();
            each.get("dependents").fieldNames().forEachRemaining(path -> dependents.put(path, handle.getDependents(path)));
            assertEquals(Members.canonical(each.get("dependents")), Members.canonical(dependents), at + " dependents");
        }
    }

    @Test
    void reportsTheDiagnosticsJavaScriptDoes() throws Exception {
        JsonNode section = fixture().get("diagnostics");
        String second = JSON.writeValueAsString(section.get("second"));
        for (JsonNode each : section.get("cases")) {
            List<Object> told = new ArrayList<>();
            Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
                .datafileString(JSON.writeValueAsString(section.get("first")))
                .context(JSON.convertValue(section.get("context"), new TypeReference<Map<String, Object>>() {}))
                .logLevel(FeaturevisorLogLevel.DEBUG)
                .onDiagnostic(diagnostic -> {
                    if (diagnostic.getCode().startsWith("schema_")) {
                        told.add(map("level", diagnostic.getLevel().name().toLowerCase(Locale.ROOT), "code", diagnostic.getCode(),
                            "details", diagnostic.getDetails()));
                    }
                }));
            Schemas s = Schemas.create(f);
            String schema = each.get("schema").asText();
            Object value = JSON.convertValue(each.get("value"), Object.class);

            SchemaResult result = s.validate(schema, value);
            assertEquals(Members.unordered(JSON.convertValue(each.get("first"), List.class)), Members.unordered(told), schema + " first");
            assertEquals(Members.canonical(each.get("issues")), Members.canonical(JSON.convertValue(result.getIssues(), Object.class)), schema);
            told.clear();
            s.validate(schema, value);
            assertEquals(Members.unordered(JSON.convertValue(each.get("again"), List.class)), Members.unordered(told), schema + " again");
            f.setDatafile(second);
            told.clear();
            s.validate(schema, value);
            assertEquals(Members.unordered(JSON.convertValue(each.get("renewed"), List.class)), Members.unordered(told), schema + " renewed");
        }
    }
}

package com.featurevisor.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.featurevisor.sdk.Evaluation;
import com.featurevisor.sdk.Featurevisor;
import com.featurevisor.sdk.FeaturevisorLogLevel;
import com.featurevisor.sdk.FeaturevisorModule;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * A schema validation as an observable schema evaluation, as the JavaScript package's
 * evaluation.spec.ts pins it, with the cases no fixture holds.
 */
class SchemaEvaluationTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String SIGN_UP = """
        {"hash":"s1","type":"object",
         "properties":{"email":{"type":"string","minLength":3},"country":{"type":"string"},"state":{"type":"string"}},
         "required":["email"],
         "messages":{"email":{"minLength":"At least {minLength} characters"}},
         "mutations":[
           {"key":"unitedStates","conditions":[{"input":"country","operator":"equals","value":"US"}],
            "operations":[{"op":"set","path":["required"],"value":["email","state"]}]},
           {"key":"loops","conditions":[{"feature":"loop"}],
            "operations":[{"op":"set","path":["required"],"value":["email","country"]}]}]}
        """;

    /** The datafile, with the mutation that reads a dependency cycle only when asked for. */
    private static String datafile(boolean cyclic) throws Exception {
        ObjectNode signUp = (ObjectNode) JSON.readTree(SIGN_UP);
        if (!cyclic) ((ArrayNode) signUp.get("mutations")).remove(1);
        ObjectNode datafile = (ObjectNode) JSON.readTree("""
            {"schemaVersion":"4","revision":"1","segments":{},
             "features":{"loop":{"hash":"f1","bucketBy":"userId","traffic":[{"key":"self","conditions":[{"feature":"loop"}],"percentage":100000}]}},
             "variables":{},"schemas":{}}
            """);
        ((ObjectNode) datafile.get("schemas")).set("signUp", signUp);
        return JSON.writeValueAsString(datafile);
    }

    private static Featurevisor instance(boolean cyclic, List<String> diagnostics, FeaturevisorModule... modules) throws Exception {
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile(cyclic))
            .logLevel(FeaturevisorLogLevel.ERROR)
            .context(Map.of("userId", "user-1"))
            .onDiagnostic(diagnostic -> diagnostics.add(diagnostic.getCode())));
        for (FeaturevisorModule module : modules) assertTrue(f.addModule(module) != null);
        return f;
    }

    private static long count(List<String> diagnostics, String code) {
        return diagnostics.stream().filter(code::equals).count();
    }

    @Test
    void modulesObserveValidationsWithTheirReasonAndDetailsNeverValuesOrMessages() throws Exception {
        List<Evaluation> seen = new ArrayList<>();
        Schemas s = Schemas.create(instance(false, new ArrayList<>(), new FeaturevisorModule("audit")
            .observeEvaluation((evaluation, options) -> {
                if ("schema".equals(evaluation.getType())) seen.add(evaluation);
            })));

        assertTrue(s.get("signUp").validate(Map.of("email", "ada@example.com")).isValid());
        assertFalse(s.get("signUp").validate(Map.of("email", "a", "country", "US")).isValid());
        assertFalse(s.get("missing").validate(Map.of()).isValid());

        assertEquals(3, seen.size());
        assertEquals(List.of("signUp valid", "signUp invalid", "missing schema_not_found"),
            List.of(seen.get(0).getKey() + " " + seen.get(0).getReason(), seen.get(1).getKey() + " " + seen.get(1).getReason(),
                seen.get(2).getKey() + " " + seen.get(2).getReason()));
        assertEquals(Map.of("valid", true, "hash", "s1", "issues", List.of()), seen.get(0).getDetails());
        Map<?, ?> invalid = (Map<?, ?>) seen.get(1).getDetails();
        assertEquals(false, invalid.get("valid"));
        assertEquals("s1", invalid.get("hash"));
        List<Object> issues = new ArrayList<>((List<?>) invalid.get("issues"));
        assertEquals(2, issues.size());
        assertTrue(issues.contains(Map.of("path", List.of("state"), "code", "required", "mutation", "unitedStates")));
        assertTrue(issues.contains(Map.of("path", List.of("email"), "code", "minLength")));
        assertEquals(Map.of("valid", false, "issues", List.of(Map.of("path", List.of(), "code", "schemaNotFound"))),
            seen.get(2).getDetails());
        String written = JSON.writeValueAsString(seen.stream().map(Evaluation::getDetails).toArray());
        assertFalse(written.contains("ada@example.com") || written.contains("At least"), written);
        // A valid answer has no issues to change.
        assertThrows(UnsupportedOperationException.class, () -> ((List<Object>) ((Map<?, ?>) seen.get(0).getDetails()).get("issues")).add("x"));
    }

    @Test
    void sharesOneValidAnswerPerSchemaEntryAndANewEntryAnswersWithItsOwnHash() throws Exception {
        List<Evaluation> seen = new ArrayList<>();
        Featurevisor f = instance(false, new ArrayList<>(), new FeaturevisorModule("audit")
            .observeEvaluation((evaluation, options) -> seen.add(evaluation)));
        Schemas s = Schemas.create(f);

        s.validate("signUp", Map.of("email", "ada@example.com"));
        s.validate("signUp", Map.of("email", "grace@example.com"));
        assertTrue(f.setDatafile(datafile(false).replace("\"hash\":\"s1\"", "\"hash\":\"s2\""), true));
        s.validate("signUp", Map.of("email", "ada@example.com"));

        assertTrue(seen.get(0).getDetails() == seen.get(1).getDetails());
        assertFalse(seen.get(0) == seen.get(1));
        assertEquals("s2", ((Map<?, ?>) seen.get(2).getDetails()).get("hash"));
    }

    @Test
    void describingAFieldIsAReadNotAnAnswerSoNothingIsObserved() throws Exception {
        List<Evaluation> seen = new ArrayList<>();
        Schemas s = Schemas.create(instance(false, new ArrayList<>(), new FeaturevisorModule("audit")
            .observeEvaluation((evaluation, options) -> seen.add(evaluation))));

        assertTrue(s.get("signUp").withInput(Map.of("country", "US")).field("state").getConstraints().isRequired());

        assertEquals(List.of(), seen);
    }

    @Test
    void aFieldInARootViewWithACheckIsObservedOnce() throws Exception {
        List<String> seen = new ArrayList<>();
        Schemas s = Schemas.create(instance(false, new ArrayList<>(), new FeaturevisorModule("audit")
            .observeEvaluation((evaluation, options) -> seen.add(evaluation.getType() + " " + evaluation.getReason()))));
        SchemaHandle signUp = s.get("signUp", new HandleOptions().refine(
            Refinement.of("notTaken", "email", (value, info) -> !"taken@example.com".equals(value)).reads("country")));

        ValidationResult result = signUp.withInput(Map.of("country", "NL")).field("email").validate("taken@example.com");

        assertEquals(List.of("refine"), result.getIssues().stream().map(SchemaIssue::getCode).collect(java.util.stream.Collectors.toList()));
        // The rules answer once. The issues the check's reads have are read, not answered.
        assertEquals(List.of("schema valid"), seen);
    }

    @Test
    void answersFromWhatAfterEvaluationReturnsValidDropsTheIssuesAndInvalidWithNoneFailsClosed() throws Exception {
        String[] turn = { null };
        Schemas s = Schemas.create(instance(false, new ArrayList<>(), new FeaturevisorModule("override")
            .afterEvaluation((evaluation, options) ->
                "schema".equals(evaluation.getType()) && turn[0] != null ? evaluation.copy().reason(turn[0]) : evaluation)));

        turn[0] = "valid";
        ValidationResult passed = s.get("signUp").validate(Map.of("email", "a"));
        assertTrue(passed.isValid());

        turn[0] = "invalid";
        ValidationResult failed = s.get("signUp").validate(Map.of("email", "ada@example.com"));
        assertEquals(1, failed.getIssues().size());
        assertEquals("refineError", failed.getIssues().get(0).getCode());
        assertEquals(List.of(), failed.getIssues().get(0).getPath());
    }

    @Test
    void aMutationWhoseConditionFailsFailsTheValueClosedReportedOnce() throws Exception {
        List<String> seen = new ArrayList<>();
        List<String> diagnostics = new ArrayList<>();
        Schemas s = Schemas.create(instance(true, diagnostics, new FeaturevisorModule("audit")
            .observeEvaluation((evaluation, options) -> seen.add(evaluation.getReason()))));

        ValidationResult result = s.get("signUp").validate(Map.of("email", "ada@example.com"));

        assertEquals(1, result.getIssues().size());
        assertEquals("refineError", result.getIssues().get(0).getCode());
        assertEquals(List.of(), result.getIssues().get(0).getPath());
        assertEquals(1, count(diagnostics, "evaluation_error"));
        assertEquals(List.of("error"), seen);
    }

    @Test
    void anAfterEvaluationThatAnswersNullFailsTheValueClosedRatherThanThrowing() throws Exception {
        List<String> diagnostics = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        Schemas s = Schemas.create(instance(false, diagnostics,
            new FeaturevisorModule("broken").afterEvaluation((evaluation, options) -> "schema".equals(evaluation.getType()) ? null : evaluation),
            new FeaturevisorModule("audit").observeEvaluation((evaluation, options) -> seen.add(evaluation.getReason()))));

        ValidationResult result = s.get("signUp").validate(Map.of("email", "ada@example.com"));

        assertEquals(List.of("refineError"), result.getIssues().stream().map(SchemaIssue::getCode).collect(java.util.stream.Collectors.toList()));
        assertEquals(1, count(diagnostics, "evaluation_error"));
        assertEquals(List.of("error"), seen);
    }

    @Test
    void wordsTheIssueOfAValueFailedClosedThroughTheApplicationsTranslator() throws Exception {
        Schemas s = Schemas.create(instance(true, new ArrayList<>()),
            new SchemasOptions().translator((issue, info) -> "translated " + issue.getCode()));

        ValidationResult result = s.get("signUp").validate(Map.of("email", "ada@example.com"));

        assertEquals(1, result.getIssues().size());
        assertEquals("refineError", result.getIssues().get(0).getCode());
        assertEquals("translated refineError", result.getIssues().get(0).getMessage());
    }

    @Test
    void stopsWordingIssuesOnceAConditionFailedAndNeverThrowsAnApplicationErrorAfterIt() throws Exception {
        AtomicInteger worded = new AtomicInteger();
        List<String> diagnostics = new ArrayList<>();
        Schemas s = Schemas.create(instance(true, diagnostics), new SchemasOptions().translator((issue, info) -> {
            worded.incrementAndGet();
            if (!issue.getCode().equals("refineError")) throw new IllegalStateException("translator broke");
            return null;
        }));

        // The value has an issue of its own, which nobody words once the cycle failed the evaluation.
        ValidationResult whole = s.get("signUp").validate(Map.of("email", "a"));
        // In a view too, where a mutation's condition is matched while the field is located.
        ValidationResult field = s.get("signUp").withInput(Map.of("country", "NL")).field("email").validate("a");

        for (ValidationResult result : List.of(whole, field)) {
            assertEquals(List.of("refineError"), result.getIssues().stream().map(SchemaIssue::getCode).collect(java.util.stream.Collectors.toList()));
        }
        assertEquals(2, worded.get());
        assertEquals(2, count(diagnostics, "evaluation_error"));
    }

    @Test
    void aTranslatorErrorOnTheRootIssueOfAValueFailedClosedReachesTheCaller() throws Exception {
        Schemas s = Schemas.create(instance(true, new ArrayList<>()), new SchemasOptions().translator((issue, info) -> {
            throw new IllegalStateException("translator broke on " + issue.getCode());
        }));

        // The caller gets the root refineError, so it is worded after the evaluation, like any other.
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
            () -> s.get("signUp").validate(Map.of("email", "ada@example.com")));

        assertEquals("translator broke on refineError", thrown.getMessage());
    }

    @Test
    void anErrorOfTheApplicationsOwnReachesTheCallerOnceModulesSawTheEvaluationFail() throws Exception {
        List<String> seen = new ArrayList<>();
        Featurevisor f = instance(false, new ArrayList<>(), new FeaturevisorModule("audit")
            .observeEvaluation((evaluation, options) -> seen.add(evaluation.getReason())));
        Schemas s = Schemas.create(f, new SchemasOptions().translator((issue, info) -> {
            throw new IllegalStateException("translator broke");
        }));

        // `required` on email has no message of the schema's own, so the translator words it.
        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> s.get("signUp").validate(Map.of()));

        assertEquals("translator broke", thrown.getMessage());
        assertEquals(List.of("error"), seen);
    }

    @Test
    void validatesFromManyThreadsEachValidationObservedOnce() throws Exception {
        List<String> seen = Collections.synchronizedList(new ArrayList<>());
        Schemas s = Schemas.create(instance(false, new ArrayList<>(), new FeaturevisorModule("audit")
            .observeEvaluation((evaluation, options) -> seen.add(evaluation.getReason()))));
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        List<java.util.concurrent.Future<Boolean>> results = new ArrayList<>();
        try {
            for (int index = 0; index < 400; index++) {
                boolean valid = index % 2 == 0;
                results.add(pool.submit(() -> s.isValid("signUp", Map.of("email", valid ? "ada@example.com" : "a"))));
            }
            for (int index = 0; index < results.size(); index++) assertEquals(index % 2 == 0, results.get(index).get());
        } finally {
            pool.shutdownNow();
        }
        assertEquals(200, seen.stream().filter("valid"::equals).count());
        assertEquals(200, seen.stream().filter("invalid"::equals).count());
    }

    @Test
    void aModuleThatReturnsEveryEvaluationCopiedWholeChangesNoValidation() throws Exception {
        List<String> seen = new ArrayList<>();
        Schemas s = Schemas.create(instance(false, new ArrayList<>(),
            new FeaturevisorModule("copier").afterEvaluation((evaluation, options) -> evaluation.copy()),
            new FeaturevisorModule("audit").observeEvaluation((evaluation, options) ->
                seen.add(evaluation.getType() + " " + evaluation.getKey() + " " + evaluation.getReason()))));

        // The copy keeps the package's reason text, its key and its details, so the result follows.
        assertTrue(s.get("signUp").validate(Map.of("email", "ada@example.com")).isValid());
        ValidationResult invalid = s.get("signUp").validate(Map.of("email", "a"));
        assertEquals(List.of("minLength"), invalid.getIssues().stream().map(SchemaIssue::getCode).collect(java.util.stream.Collectors.toList()));
        assertEquals(List.of("email"), invalid.getIssues().get(0).getPath());

        assertEquals(List.of("schema signUp valid", "schema signUp invalid"), seen);
    }

    @Test
    void aModuleThatWritesIntoTheSharedValidAnswerFailsTheValueClosedAndChangesNoOtherValidation() throws Exception {
        List<String> diagnostics = new ArrayList<>();
        boolean[] write = { true };
        Schemas s = Schemas.create(instance(false, diagnostics, new FeaturevisorModule("writer").afterEvaluation((evaluation, options) -> {
            if (write[0] && "schema".equals(evaluation.getType())) {
                @SuppressWarnings("unchecked") Map<String, Object> details = (Map<String, Object>) evaluation.getDetails();
                details.put("valid", false);
            }
            return evaluation;
        })));

        ValidationResult written = s.get("signUp").validate(Map.of("email", "ada@example.com"));
        assertEquals("refineError", written.getIssues().get(0).getCode());
        assertEquals(1, count(diagnostics, "evaluation_error"));

        write[0] = false;
        assertTrue(s.get("signUp").validate(Map.of("email", "ada@example.com")).isValid());
    }
}

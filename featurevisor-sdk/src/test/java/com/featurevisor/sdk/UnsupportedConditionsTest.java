package com.featurevisor.sdk;

import static com.featurevisor.sdk.ConditionTesting.JSON;
import static com.featurevisor.sdk.ConditionTesting.codes;
import static com.featurevisor.sdk.ConditionTesting.create;
import static com.featurevisor.sdk.ConditionTesting.datafile;
import static com.featurevisor.sdk.ConditionTesting.leaf;
import static com.featurevisor.sdk.ConditionTesting.ordered;
import static com.featurevisor.sdk.ConditionTesting.rule;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * Conditions this SDK does not know, beyond what conditions-value-from.json pins: when they are
 * checked, how often they are reported, and how package conditions are checked per reader.
 */
class UnsupportedConditionsTest {
    @Test
    void schemaTwoDefinitionsAreCheckedOnLoadingAndRetainedOnesAreNotReportedAgain() throws Exception {
        String unknown = "[{\"attribute\":\"country\",\"operator\":\"equalsIgnoringCase\",\"value\":\"NL\"}]";
        String first = "{\"schemaVersion\":\"2\",\"revision\":\"1\",\"featurevisorVersion\":\"4.99.0\","
            + "\"segments\":{\"future\":{\"conditions\":" + JSON.writeValueAsString(unknown) + "},"
            + "\"dutch\":{\"conditions\":[{\"attribute\":\"country\",\"operator\":\"equals\",\"value\":\"nl\"}]}},"
            + "\"features\":{"
            + "\"subject\":{\"bucketBy\":\"userId\",\"traffic\":[{\"key\":\"1\",\"segments\":{\"not\":[\"future\"]},\"percentage\":100000,\"allocation\":[]}]},"
            + "\"other\":{\"bucketBy\":\"userId\",\"traffic\":[{\"key\":\"1\",\"segments\":\"dutch\",\"percentage\":100000,\"allocation\":[]}]}}}";
        List<FeaturevisorDiagnostic> diagnostics = new ArrayList<>();
        Featurevisor f = create(first, diagnostics);
        try {
            // Reported while loading, before anything is evaluated.
            assertEquals(List.of(Supported.CODE), codes(diagnostics));
            FeaturevisorDiagnostic diagnostic = diagnostics.get(0);
            assertEquals(FeaturevisorLogLevel.WARN, diagnostic.getLevel());
            assertEquals("segment", diagnostic.getDetails().get("entityType"));
            assertEquals("future", diagnostic.getDetails().get("entityKey"));
            assertEquals("operator equalsIgnoringCase", diagnostic.getDetails().get("construct"));
            assertEquals("4.99.0", diagnostic.getDetails().get("featurevisorVersion"));

            Map<String, Object> dutch = Map.of("userId", "user-1", "country", "nl");
            // Through a segment reference and under not, the unknown construct still does not match.
            assertFalse(f.isEnabled("subject", dutch));
            assertTrue(f.isEnabled("other", dutch));

            // A partial update that leaves the segment alone does not report it again.
            f.setDatafile("{\"schemaVersion\":\"2\",\"revision\":\"2\",\"segments\":{},\"features\":{"
                + "\"other\":{\"bucketBy\":\"userId\",\"traffic\":[{\"key\":\"1\",\"segments\":\"*\",\"percentage\":100000,\"allocation\":[]}]}}}");
            assertEquals(1, diagnostics.size());
            assertFalse(f.isEnabled("subject", dutch));

            // Replacing it does.
            f.setDatafile("{\"schemaVersion\":\"2\",\"revision\":\"3\",\"segments\":{\"future\":{\"conditions\":"
                + JSON.writeValueAsString(unknown) + "}},\"features\":{}}");
            assertEquals(List.of(Supported.CODE, Supported.CODE), codes(diagnostics));
        } finally {
            f.close();
        }
    }

    @Test
    void schemaFourDefinitionsAreCheckedOnFirstReadAndReportedOnce() throws Exception {
        Map<String, Object> feature = new LinkedHashMap<>();
        feature.put("bucketBy", "userId");
        feature.put("force", List.of(Map.of(
            "conditions", Map.of("attribute", "country", "operator", "equals", "value", "nl", "caseInsensitive", true),
            "enabled", true)));
        feature.put("traffic", List.of(
            rule("first", Map.of("not", List.of(Map.of("attribute", "country", "operator", "equalsIgnoringCase", "value", "NL")))),
            rule("second", leaf("country", "equals", Map.of("session", "country"))),
            rule("everyone", "*")));
        List<FeaturevisorDiagnostic> diagnostics = new ArrayList<>();
        Featurevisor f = create(datafile(Map.of(), Map.of("subject", feature), Map.of()), diagnostics);
        try {
            assertEquals(List.of(), diagnostics);
            for (int attempt = 0; attempt < 3; attempt++) {
                Evaluation evaluation = f.evaluateFlag("subject", Map.of("userId", "user-1", "country", "nl"));
                assertEquals("everyone", evaluation.getRuleKey());
                assertEquals(Boolean.TRUE, evaluation.getEnabled());
            }
            // One diagnostic for the definition, naming its first unknown construct, and no
            // featurevisorVersion when the datafile does not say.
            assertEquals(List.of(Supported.CODE), codes(diagnostics));
            Map<String, Object> details = diagnostics.get(0).getDetails();
            assertEquals("feature", details.get("entityType"));
            assertEquals("subject", details.get("entityKey"));
            assertEquals("key caseInsensitive", details.get("construct"));
            assertFalse(details.containsKey("featurevisorVersion"));
        } finally {
            f.close();
        }
    }

    @Test
    void anUnknownConstructInAnOverrideFailsOnlyThatOverride() throws Exception {
        Map<String, Object> override = new LinkedHashMap<>();
        override.put("key", "unknown");
        override.put("conditions", leaf("country", "notEquals", ordered("attribute", "billingCountry", "ignoreCase", true)));
        override.put("value", "unknown");
        Map<String, Object> dutch = new LinkedHashMap<>();
        dutch.put("key", "dutch");
        dutch.put("conditions", Map.of("attribute", "country", "operator", "equals", "value", "nl"));
        dutch.put("value", "dutch");
        Map<String, Object> rule = rule("everyone", "*");
        rule.put("variableOverrides", Map.of("label", List.of(override, dutch)));
        Map<String, Object> feature = Map.of("bucketBy", "userId",
            "variablesSchema", Map.of("label", Map.of("type", "string", "defaultValue", "default")),
            "traffic", List.of(rule));
        List<FeaturevisorDiagnostic> diagnostics = new ArrayList<>();
        Featurevisor f = create(datafile(Map.of(), Map.of("subject", feature), Map.of()), diagnostics);
        try {
            Evaluation evaluation = f.evaluateVariable("subject", "label", Map.of("userId", "user-1", "country", "nl"));
            assertEquals("dutch", evaluation.getVariableValue());
            assertEquals(List.of(Supported.CODE), codes(diagnostics));
            assertEquals("valueFrom attribute,ignoreCase", diagnostics.get(0).getDetails().get("construct"));
        } finally {
            f.close();
        }
    }

    @Test
    void packageConditionsAreCheckedOncePerConditionsAndSetOfReaders() throws Exception {
        List<FeaturevisorDiagnostic> diagnostics = new ArrayList<>();
        Featurevisor f = create(datafile(Map.of(), Map.of(), Map.of()), diagnostics);
        AtomicReference<FeaturevisorModuleApi> api = new AtomicReference<>();
        f.addModule(new FeaturevisorModule("@featurevisor/schemas").setup(api::set));
        try {
            Map<String, Object> conditions = ordered("input", "country", "operator", "equals", "value", "nl");
            MatchConditionsOptions withoutReaders = new MatchConditionsOptions().type("schema").key("address");
            MatchConditionsOptions withReaders = new MatchConditionsOptions().type("schema").key("address")
                .reader("input", path -> "nl");
            // Without its reader, the leaf is a construct this SDK does not know.
            assertFalse(api.get().matchConditions(conditions, Map.of(), withoutReaders));
            assertFalse(api.get().matchConditions(conditions, Map.of(), withoutReaders));
            // With it, the same conditions object is known, whatever the first call found.
            assertTrue(api.get().matchConditions(conditions, Map.of(), withReaders));
            assertFalse(api.get().matchConditions(conditions, Map.of(), withoutReaders));
            assertEquals(List.of(Supported.CODE), codes(diagnostics));
            Map<String, Object> details = diagnostics.get(0).getDetails();
            assertEquals("schema", details.get("entityType"));
            assertEquals("address", details.get("entityKey"));
            assertEquals("comparison input,operator,value", details.get("construct"));

            // The same in a package evaluation, where a source no reader knows fails closed under not.
            Object unknownSource = Map.of("not", List.of(Map.of("input", "country", "operator", "equals",
                "valueFrom", Map.of("session", "country"))));
            boolean matched = api.get().evaluate(new PackageEvaluationRequest("schema", "signUp"),
                scope -> scope.matchConditions(unknownSource, Map.of("input", path -> "nl")));
            assertFalse(matched);
            assertEquals(List.of(Supported.CODE, Supported.CODE), codes(diagnostics));
            assertEquals("signUp", diagnostics.get(1).getDetails().get("entityKey"));
            assertEquals("valueFrom session", diagnostics.get(1).getDetails().get("construct"));
        } finally {
            f.close();
        }
    }

    @Test
    void packageChecksLastADatafileAndNeverReportTwiceInOne() throws Exception {
        List<FeaturevisorDiagnostic> diagnostics = new ArrayList<>();
        Featurevisor f = create(datafile(Map.of(), Map.of(), Map.of()), diagnostics);
        AtomicReference<FeaturevisorModuleApi> api = new AtomicReference<>();
        f.addModule(new FeaturevisorModule("@featurevisor/schemas").setup(api::set));
        try {
            Object unknown = ordered("not", List.of(ordered("session", "pages", "operator", "greaterThan", "value", 3)));
            MatchConditionsOptions noKey = new MatchConditionsOptions().type("schema");
            assertFalse(api.get().matchConditions(unknown, Map.of(), noKey));
            assertEquals(List.of(Supported.CODE), codes(diagnostics));
            // A package that names no key leaves entityKey out.
            assertEquals("schema", diagnostics.get(0).getDetails().get("entityType"));
            assertFalse(diagnostics.get(0).getDetails().containsKey("entityKey"));

            // More conditions than the caches keep start them over, and a construct reported
            // before is not reported again.
            for (int index = 0; index <= InstanceEvaluationDataProvider.PACKAGE_CHECKS_KEPT * 2; index++) {
                Object known = Map.of("attribute", "country", "operator", "equals", "value", "nl" + index);
                assertFalse(api.get().matchConditions(known, Map.of("country", "de"), noKey));
                String text = "{\"attribute\":\"country\",\"operator\":\"equals\",\"value\":\"de" + index + "\"}";
                assertFalse(api.get().matchConditions(text, Map.of("country", "nl"), noKey));
            }
            assertTrue(provider(f).getCachedParsedTextCount() <= InstanceEvaluationDataProvider.PARSED_TEXTS_KEPT);
            assertFalse(api.get().matchConditions(unknown, Map.of(), noKey));
            assertEquals(1, diagnostics.size());

            // The order readers are given in names the same set, so the check is kept once.
            MatchConditionsOptions inputFirst = new MatchConditionsOptions().type("schema").key("a")
                .reader("input", path -> "nl").reader("other", path -> "nl");
            MatchConditionsOptions otherFirst = new MatchConditionsOptions().type("schema").key("a")
                .reader("other", path -> "nl").reader("input", path -> "nl");
            assertEquals(InstanceEvaluationDataProvider.readerNames(inputFirst.getReaders()),
                InstanceEvaluationDataProvider.readerNames(otherFirst.getReaders()));
            assertFalse(api.get().matchConditions(unknown, Map.of(), inputFirst));
            assertFalse(api.get().matchConditions(unknown, Map.of(), otherFirst));
            assertEquals(2, diagnostics.size());

            // A new datafile checks the same conditions again, and may report them again.
            f.setDatafile(datafile(Map.of(), Map.of(), Map.of()).replace("\"revision\":\"1\"", "\"revision\":\"2\""));
            assertFalse(api.get().matchConditions(unknown, Map.of(), noKey));
            assertFalse(api.get().matchConditions(unknown, Map.of(), noKey));
            assertEquals(List.of(Supported.CODE, Supported.CODE, Supported.CODE), codes(diagnostics));
        } finally {
            f.close();
        }
    }

    @Test
    void anOperatorThatIsNotTextDoesNotMatchAndSaysNothingInObjectsBuiltInCode() throws Exception {
        List<FeaturevisorDiagnostic> diagnostics = new ArrayList<>();
        Featurevisor f = create(datafile(Map.of(), Map.of(), Map.of()), diagnostics);
        AtomicReference<FeaturevisorModuleApi> api = new AtomicReference<>();
        f.addModule(new FeaturevisorModule("@featurevisor/schemas").setup(api::set));
        try {
            Map<String, Object> leaf = ordered("attribute", "country", "operator", 5, "value", "nl");
            MatchConditionsOptions options = new MatchConditionsOptions().type("schema").key("signUp");
            assertFalse(api.get().matchConditions(leaf, Map.of("country", "nl"), options));
            assertTrue(api.get().matchConditions(ordered("not", List.of(leaf)), Map.of("country", "nl"), options));
            assertEquals(List.of(), codes(diagnostics));
        } finally {
            f.close();
        }
    }

    @Test
    void packageMemoriesStartOverAtTheirBound() throws Exception {
        List<FeaturevisorDiagnostic> diagnostics = new ArrayList<>();
        Featurevisor f = create(datafile(Map.of(), Map.of(), Map.of()), diagnostics);
        AtomicReference<FeaturevisorModuleApi> api = new AtomicReference<>();
        f.addModule(new FeaturevisorModule("@featurevisor/schemas").setup(api::set));
        try {
            InstanceEvaluationDataProvider data = provider(f);
            int kept = InstanceEvaluationDataProvider.PACKAGE_REPORTS_KEPT;
            Object unknown = ordered("session", "pages", "operator", "greaterThan", "value", 3);
            // Entries named at run time fill the reports, each reporting once.
            for (int index = 0; index < kept; index++) {
                assertFalse(api.get().matchConditions(unknown, Map.of(), new MatchConditionsOptions().type("schema").key("k" + index)));
            }
            assertEquals(kept, diagnostics.size());
            assertEquals(kept, data.getCachedPackageReportCount());
            // A full memory does not report what it holds again.
            assertFalse(api.get().matchConditions(unknown, Map.of(), new MatchConditionsOptions().type("schema").key("k0")));
            assertEquals(kept, diagnostics.size());
            // An entry not seen before still reports, and the memory starts over to hold it.
            assertFalse(api.get().matchConditions(unknown, Map.of(), new MatchConditionsOptions().type("schema").key("new")));
            assertEquals(kept + 1, diagnostics.size());
            assertEquals(1, data.getCachedPackageReportCount());
            // One reported before reports again once in the new cycle, never on every call.
            for (int call = 0; call < 3; call++) {
                assertFalse(api.get().matchConditions(unknown, Map.of(), new MatchConditionsOptions().type("schema").key("k0")));
            }
            assertEquals(kept + 2, diagnostics.size());

            // Conditions objects built at run time never grow the check cache past its bound,
            // and each object with a construct this SDK does not know is still answered so.
            for (int index = 0; index <= InstanceEvaluationDataProvider.PACKAGE_CHECKS_KEPT * 2; index++) {
                Object made = ordered("session", "pages", "operator", "greaterThan", "value", index);
                assertFalse(api.get().matchConditions(made, Map.of(), new MatchConditionsOptions().type("schema").key("k0")));
                assertTrue(data.getCachedPackageCheckCount() <= InstanceEvaluationDataProvider.PACKAGE_CHECKS_KEPT);
                assertTrue(data.getCachedPackageReportCount() <= kept);
            }
            assertEquals(kept + 2, diagnostics.size());
        } finally {
            f.close();
        }
    }

    @Test
    void anEntryReportsEachConstructItDoesNotKnowOnce() throws Exception {
        List<FeaturevisorDiagnostic> diagnostics = new ArrayList<>();
        Featurevisor f = create(datafile(Map.of(), Map.of(), Map.of()), diagnostics);
        AtomicReference<FeaturevisorModuleApi> api = new AtomicReference<>();
        f.addModule(new FeaturevisorModule("@featurevisor/schemas").setup(api::set));
        try {
            Map<String, ConditionReader> readers = Map.of("input", path -> "a");
            // Two conditions of one entry, each with its own construct, and the first again.
            List<String> texts = List.of(
                "{\"input\":\"email\",\"operator\":\"equalsIgnoringCase\",\"value\":\"a\"}",
                "{\"input\":\"email\",\"operator\":\"equals\",\"valueFrom\":{\"session\":\"email\"}}",
                "[{\"input\":\"email\",\"operator\":\"equalsIgnoringCase\",\"value\":\"b\"}]");
            for (String text : texts) {
                boolean matched = api.get().evaluate(new PackageEvaluationRequest("schema", "signUp"),
                    scope -> scope.matchConditions(text, readers));
                assertFalse(matched, text);
            }
            List<Object> constructs = new ArrayList<>();
            for (FeaturevisorDiagnostic diagnostic : diagnostics) constructs.add(diagnostic.getDetails().get("construct"));
            assertEquals(List.of("operator equalsIgnoringCase", "valueFrom session"), constructs);
        } finally {
            f.close();
        }
    }

    @Test
    void aPackageThatChangesItsConditionsGetsAnswersForThem() throws Exception {
        List<FeaturevisorDiagnostic> diagnostics = new ArrayList<>();
        Featurevisor f = create(datafile(Map.of(), Map.of(), Map.of()), diagnostics);
        AtomicReference<FeaturevisorModuleApi> api = new AtomicReference<>();
        f.addModule(new FeaturevisorModule("@featurevisor/schemas").setup(api::set));
        try {
            Map<String, ConditionReader> readers = Map.of("input", path -> "nl");
            Map<String, Object> leaf = new LinkedHashMap<>(Map.of("attribute", "country", "operator", "equals", "value", "nl"));
            Map<String, Object> read = new LinkedHashMap<>(Map.of("input", "country", "operator", "equals", "value", "be"));
            List<Object> conditions = List.of(Map.of("or", List.of(leaf, read)));
            java.util.function.Supplier<Boolean> match = () -> api.get().evaluate(
                new PackageEvaluationRequest("schema", "signUp").context(Map.of("country", "nl")),
                scope -> scope.matchConditions(conditions, readers));
            assertTrue(match.get());
            // The same objects, changed after the first match, are matched as they are now.
            leaf.put("value", "de");
            assertFalse(match.get());
            read.put("value", "nl");
            assertTrue(match.get());
            assertEquals(List.of(), diagnostics);
        } finally {
            f.close();
        }
    }

    /** The instance's datafile, for what its caches hold. */
    private static InstanceEvaluationDataProvider provider(Featurevisor f) throws Exception {
        java.lang.reflect.Field field = Featurevisor.class.getDeclaredField("evaluationData");
        field.setAccessible(true);
        return (InstanceEvaluationDataProvider) field.get(f);
    }

    @Test
    void eachPackageEntryReportsItsUnknownConditionsOnce() throws Exception {
        List<FeaturevisorDiagnostic> diagnostics = new ArrayList<>();
        Featurevisor f = create(datafile(Map.of(), Map.of(), Map.of()), diagnostics);
        AtomicReference<FeaturevisorModuleApi> api = new AtomicReference<>();
        f.addModule(new FeaturevisorModule("@featurevisor/schemas").setup(api::set));
        try {
            // The same text, so both entries share one parsed conditions object.
            String unknown = "{\"input\":\"email\",\"operator\":\"equals\",\"valueFrom\":{\"session\":\"email\"}}";
            Map<String, ConditionReader> readers = Map.of("input", path -> "a");
            for (String key : List.of("signUp", "signUp", "checkout")) {
                boolean matched = api.get().evaluate(new PackageEvaluationRequest("schema", key),
                    scope -> scope.matchConditions(unknown, readers));
                assertFalse(matched, key);
            }
            List<Object> keys = new ArrayList<>();
            for (FeaturevisorDiagnostic diagnostic : diagnostics) keys.add(diagnostic.getDetails().get("entityKey"));
            assertEquals(List.of(Supported.CODE, Supported.CODE), codes(diagnostics));
            assertEquals(List.of("signUp", "checkout"), keys);
        } finally {
            f.close();
        }
    }
}

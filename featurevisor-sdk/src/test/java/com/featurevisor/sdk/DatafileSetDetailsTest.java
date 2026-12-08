package com.featurevisor.sdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * datafile_set details are worked out only when a listener or an info diagnostic receiver reads
 * them, as in JavaScript.
 */
class DatafileSetDetailsTest {
    private static String datafile(String revision, String country, String features) {
        return "{\"schemaVersion\":\"4\",\"revision\":\"" + revision + "\",\"segments\":{"
            + "\"netherlands\":{\"conditions\":{\"attribute\":\"country\",\"operator\":\"equals\",\"value\":\"" + country + "\"}},"
            + "\"benelux\":{\"conditions\":[\"netherlands\"]}},\"features\":" + features + ",\"variables\":{}}";
    }

    private static final String FEATURES = "{"
        + "\"checkout\":{\"hash\":\"checkout-1\",\"bucketBy\":\"userId\",\"conditions\":\"benelux\",\"traffic\":[{\"key\":\"all\",\"conditions\":\"*\",\"percentage\":100000}]},"
        + "\"payments\":{\"hash\":\"payments-1\",\"bucketBy\":\"userId\",\"conditions\":{\"feature\":\"checkout\"},\"traffic\":[{\"key\":\"all\",\"conditions\":\"*\",\"percentage\":100000}]},"
        + "\"simple\":{\"hash\":\"simple-1\",\"bucketBy\":\"userId\",\"traffic\":[{\"key\":\"all\",\"conditions\":\"*\",\"percentage\":100000}]}}";

    private static String datafile(String revision, String country) {
        return datafile(revision, country, FEATURES);
    }

    private static Featurevisor create(String datafile, FeaturevisorLogLevel level, List<FeaturevisorDiagnostic> diagnostics) {
        Featurevisor.FeaturevisorOptions options = new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile)
            .logLevel(level);
        if (diagnostics != null) options.onDiagnostic(diagnostics::add);
        return Featurevisor.createFeaturevisor(options);
    }

    /** Whether the instance kept a dependency index, the work a skipped update leaves out. */
    private static boolean keepsIndex(Featurevisor f) throws Exception {
        Field field = Featurevisor.class.getDeclaredField("evaluationData");
        field.setAccessible(true);
        return ((InstanceEvaluationDataProvider) field.get(f)).getCachedDependencyIndexCount() > 0;
    }

    private static List<String> sorted(FeaturevisorEventDetails details, String key) {
        return ((List<?>) details.get(key)).stream().map(String::valueOf).sorted().collect(Collectors.toList());
    }

    @Test
    void anUpdateNobodyReadsStillAppliesAndReportsNothing() throws Exception {
        List<FeaturevisorDiagnostic> diagnostics = new ArrayList<>();
        Featurevisor f = create(datafile("1", "nl"), FeaturevisorLogLevel.WARN, diagnostics);
        Map<String, Object> context = Map.of("userId", "user-4", "country", "be");
        assertFalse(f.isEnabled("payments", context));
        assertTrue(f.setDatafile(datafile("2", "be")));
        assertTrue(f.setDatafile(datafile("3", "be", "{}")));
        assertTrue(f.isEnabled("payments", context));
        assertEquals("3", f.getRevision());
        assertEquals(List.of(), diagnostics);
        assertFalse(keepsIndex(f));
    }

    @Test
    void aLateListenerReceivesWhatAFreshInstanceWould() {
        Featurevisor quiet = create(datafile("1", "nl"), FeaturevisorLogLevel.FATAL, null);
        Featurevisor listening = create(datafile("1", "nl"), FeaturevisorLogLevel.FATAL, null);
        List<FeaturevisorEventDetails> always = new ArrayList<>();
        listening.on(FeaturevisorEventName.DATAFILE_SET, always::add);
        for (Featurevisor f : List.of(quiet, listening)) {
            f.setDatafile(datafile("2", "de"));
            f.setDatafile(datafile("3", "be"), true);
            f.setDatafile("{\"schemaVersion\":\"4\",\"revision\":\"4\",\"segments\":{},\"features\":{}}");
        }
        List<FeaturevisorEventDetails> late = new ArrayList<>();
        quiet.on(FeaturevisorEventName.DATAFILE_SET, late::add);
        for (Featurevisor f : List.of(quiet, listening)) f.setDatafile(datafile("5", "lu"));
        assertEquals(1, late.size());
        FeaturevisorEventDetails last = always.get(always.size() - 1);
        for (String key : List.of("features", "variables", "segments")) {
            assertEquals(sorted(last, key), sorted(late.get(0), key), key);
        }
        assertEquals(List.of("checkout", "payments"), sorted(late.get(0), "features"));
        assertEquals(List.of("netherlands"), sorted(late.get(0), "segments"));
    }

    @Test
    void setLogLevelInfoBringsTheDiagnosticBack() {
        List<FeaturevisorDiagnostic> diagnostics = new ArrayList<>();
        Featurevisor f = create(datafile("1", "nl"), FeaturevisorLogLevel.WARN, diagnostics);
        f.setDatafile(datafile("2", "de"));
        f.setLogLevel(FeaturevisorLogLevel.INFO);
        f.setDatafile(datafile("3", "be"));
        assertEquals(List.of("datafile_set"), diagnostics.stream().map(FeaturevisorDiagnostic::getCode).collect(Collectors.toList()));
        assertEquals("2", diagnostics.get(0).getDetails().get("previousRevision"));
    }

    @Test
    void aChildsListenerAndModuleSubscriptionsAtInfoCount() throws Exception {
        Featurevisor f = create(datafile("1", "nl"), FeaturevisorLogLevel.FATAL, null);
        ChildInstance child = f.spawn(Map.of("country", "be"));
        List<FeaturevisorEventDetails> events = new ArrayList<>();
        FeaturevisorUnsubscribe stop = child.on(FeaturevisorEventName.DATAFILE_SET, events::add);
        f.setDatafile(datafile("2", "be"));
        assertEquals(1, events.size());
        assertTrue(keepsIndex(f));
        stop.unsubscribe();
        f.setDatafile(datafile("3", "de"));
        assertEquals(1, events.size());
        assertFalse(keepsIndex(f));

        AtomicReference<FeaturevisorModuleApi> api = new AtomicReference<>();
        f.addModule(new FeaturevisorModule("details-test").setup(api::set));
        List<FeaturevisorDiagnostic> warn = new ArrayList<>();
        List<FeaturevisorDiagnostic> info = new ArrayList<>();
        Runnable stopWarn = api.get().onDiagnostic(warn::add, new FeaturevisorModuleDiagnosticOptions(FeaturevisorLogLevel.WARN));
        f.setDatafile(datafile("4", "be"));
        assertEquals(List.of(), warn);
        assertFalse(keepsIndex(f));
        Runnable stopInfo = api.get().onDiagnostic(info::add, new FeaturevisorModuleDiagnosticOptions(FeaturevisorLogLevel.INFO));
        f.setDatafile(datafile("5", "de"));
        assertEquals(1, info.size());
        assertEquals("datafile_set", info.get(0).getCode());
        assertTrue(keepsIndex(f));
        stopInfo.run();
        stopWarn.run();
        f.setDatafile(datafile("6", "be"));
        assertEquals(1, info.size());
        assertFalse(keepsIndex(f));
    }

    @Test
    void aFeatureReadingAVariableOnTheOtherSideOfAComparisonChangesWithIt() throws Exception {
        String first = "{\"schemaVersion\":\"4\",\"revision\":\"1\",\"segments\":{},\"features\":{"
            + "\"banner\":{\"hash\":\"b1\",\"bucketBy\":\"userId\",\"traffic\":[{\"key\":\"free\",\"conditions\":"
            + "[{\"attribute\":\"cartTotal\",\"operator\":\"greaterThanOrEquals\",\"valueFrom\":{\"variable\":\"threshold\"}}],"
            + "\"percentage\":100000}]},"
            + "\"express\":{\"hash\":\"e1\",\"bucketBy\":\"userId\",\"traffic\":[{\"key\":\"all\",\"conditions\":"
            + "[{\"attribute\":\"cartTotal\",\"operator\":\"greaterThanOrEquals\",\"valueFrom\":{\"feature\":\"shipping\",\"variable\":\"minimum\"}}],"
            + "\"percentage\":100000}]},"
            + "\"shipping\":{\"hash\":\"s1\",\"bucketBy\":\"userId\",\"variablesSchema\":{\"minimum\":{\"type\":\"integer\",\"defaultValue\":2500}},"
            + "\"traffic\":[{\"key\":\"all\",\"conditions\":\"*\",\"percentage\":100000}]},"
            + "\"simple\":{\"hash\":\"simple-1\",\"bucketBy\":\"userId\",\"traffic\":[{\"key\":\"all\",\"conditions\":\"*\",\"percentage\":100000}]}},"
            + "\"variables\":{\"threshold\":{\"hash\":\"t1\",\"type\":\"integer\",\"defaultValue\":5000}}}";
        Featurevisor f = create(first, FeaturevisorLogLevel.FATAL, null);
        List<FeaturevisorEventDetails> events = new ArrayList<>();
        f.on(FeaturevisorEventName.DATAFILE_SET, events::add);
        Map<String, Object> context = Map.of("userId", "user-1", "cartTotal", 4000);
        assertFalse(f.isEnabled("banner", context));

        // A partial update of the variable alone: the feature reading it through valueFrom changes too.
        f.setDatafile("{\"schemaVersion\":\"4\",\"revision\":\"2\",\"segments\":{},\"features\":{},"
            + "\"variables\":{\"threshold\":{\"hash\":\"t2\",\"type\":\"integer\",\"defaultValue\":3000}}}");
        assertTrue(f.isEnabled("banner", context));
        assertEquals(List.of("banner"), sorted(events.get(0), "features"));
        assertEquals(List.of("threshold"), sorted(events.get(0), "variables"));

        // And a feature whose variable is read on the other side.
        f.setDatafile("{\"schemaVersion\":\"4\",\"revision\":\"3\",\"segments\":{},\"features\":{"
            + "\"shipping\":{\"hash\":\"s2\",\"bucketBy\":\"userId\",\"variablesSchema\":{\"minimum\":{\"type\":\"integer\",\"defaultValue\":5000}},"
            + "\"traffic\":[{\"key\":\"all\",\"conditions\":\"*\",\"percentage\":100000}]}}}");
        assertEquals(List.of("express", "shipping"), sorted(events.get(1), "features"));
        f.close();
    }
}

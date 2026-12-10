package com.featurevisor.sdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * The evaluation contract, as the JavaScript SDK's evaluationContract.spec.ts pins it, with the
 * cases no fixture holds, and what threads add: a read on another thread during a bulk read is
 * the application's own, and observers stay safe while modules change.
 */
class EvaluationContractTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static String datafile(String revision) {
        return """
            {"schemaVersion":"4","revision":"%s","segments":{},
             "features":{
               "paid":{"hash":"f1","bucketBy":"userId","traffic":[{"key":"everyone","conditions":"*","percentage":100000}]},
               "plain":{"hash":"f2","bucketBy":"userId","variations":[{"value":"control"},{"value":"treatment"}],
                 "variablesSchema":{"limit":{"type":"integer","defaultValue":5}},
                 "traffic":[{"key":"everyone","conditions":"*","percentage":100000,"allocation":[{"variation":"treatment","range":[0,100000]}]}]},
               "checkout":{"hash":"f3","bucketBy":"userId","traffic":[{"key":"paying","conditions":[{"feature":"paid"}],"percentage":100000}]},
               "beta":{"hash":"f4","bucketBy":"userId","traffic":[{"key":"light","conditions":[{"variable":"theme","operator":"equals","value":"light"}],"percentage":100000}]},
               "loop":{"hash":"f5","bucketBy":"userId","traffic":[{"key":"self","conditions":[{"feature":"loop"}],"percentage":100000}]},
               "twice":{"hash":"f6","bucketBy":"userId","traffic":[
                 {"key":"dutch","conditions":[{"feature":"paid"},{"attribute":"country","operator":"equals","value":"nl"}],"percentage":100000},
                 {"key":"paying","conditions":[{"feature":"paid"}],"percentage":100000}]}
             },
             "variables":{
               "theme":{"type":"string","defaultValue":"light"},
               "legacy":{"type":"string","defaultValue":"old","deprecated":true}
             }}
            """.formatted(revision);
    }

    /** What an observer saw: type, key, reason and source. */
    private static String seen(Evaluation evaluation, ObserveEvaluationOptions options) {
        return evaluation.getType() + " " + evaluation.getKey() + " " + evaluation.getReason() + " " + options.getSource();
    }

    private static FeaturevisorModule observer(List<String> seen) {
        return new FeaturevisorModule("audit").observeEvaluation((evaluation, options) -> seen.add(seen(evaluation, options)));
    }

    private static final class Setup {
        final Featurevisor f;
        final FeaturevisorModuleApi api;
        final List<String> diagnostics;

        Setup(Featurevisor f, FeaturevisorModuleApi api, List<String> diagnostics) {
            this.f = f;
            this.api = api;
            this.diagnostics = diagnostics;
        }

        long count(String code) {
            synchronized (diagnostics) {
                return diagnostics.stream().filter(code::equals).count();
            }
        }
    }

    private static Setup setup(FeaturevisorModule... modules) {
        List<String> diagnostics = Collections.synchronizedList(new ArrayList<>());
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile("1"))
            .logLevel(FeaturevisorLogLevel.ERROR)
            .context(Map.of("userId", "user-1"))
            .onDiagnostic(diagnostic -> diagnostics.add(diagnostic.getCode())));
        for (FeaturevisorModule module : modules) assertTrue(f.addModule(module) != null);
        AtomicReference<FeaturevisorModuleApi> api = new AtomicReference<>();
        f.addModule(new FeaturevisorModule("@featurevisor/test").setup(api::set));
        return new Setup(f, api.get(), diagnostics);
    }

    // observeEvaluation

    @Test
    void seesEveryApplicationReadOnceWithItsKeyTypeReasonAndContext() {
        List<String> seen = new ArrayList<>();
        List<Object> regions = new ArrayList<>();
        Featurevisor f = setup(new FeaturevisorModule("audit")
            .beforeEvaluation(options -> {
                Map<String, Object> context = new HashMap<>(options.getContext());
                context.put("region", "eu");
                return options.copy().context(context);
            })
            .observeEvaluation((evaluation, options) -> {
                seen.add(seen(evaluation, options));
                regions.add(options.getContext().get("region"));
            })).f;

        assertTrue(f.isEnabled("paid"));
        assertEquals("treatment", f.getVariation("plain"));
        assertEquals(5, f.getVariable("plain", "limit"));
        assertEquals("light", f.getVariable("theme"));

        assertEquals(List.of(
            "flag paid rule application",
            "variation plain allocated application",
            "variable plain variable_default application",
            "variable theme variable_default application"), seen);
        // The context after every beforeEvaluation.
        assertEquals(List.of("eu", "eu", "eu", "eu"), regions);
    }

    @Test
    void handsObserversTheContextReadOnly() {
        AtomicReference<Throwable> refused = new AtomicReference<>();
        Featurevisor f = setup(new FeaturevisorModule("writer").observeEvaluation((evaluation, options) ->
            refused.set(assertThrows(UnsupportedOperationException.class, () -> options.getContext().put("region", "eu"))))).f;

        assertTrue(f.isEnabled("paid"));
        assertTrue(refused.get() instanceof UnsupportedOperationException);
    }

    @Test
    void seesDependenciesAsTheirOwnEvaluationsBeforeTheOneThatAskedForThem() {
        List<String> seen = new ArrayList<>();
        Featurevisor f = setup(observer(seen)).f;

        assertTrue(f.isEnabled("checkout"));
        assertTrue(f.isEnabled("beta"));

        assertEquals(List.of(
            "flag paid rule dependency",
            "flag checkout rule application",
            "variable theme variable_default dependency",
            "flag beta rule application"), seen);
    }

    @Test
    void seesBulkReadsAsBulkAChildsIncludedAndAChildsOtherReadsAsApplication() {
        List<String> seen = new ArrayList<>();
        Featurevisor f = setup(observer(seen)).f;

        f.getFeatureEvaluations(Map.of(), List.of("paid"));
        f.getVariableEvaluations(Map.of(), List.of("theme"), null);
        f.spawn(Map.of("userId", "user-2")).isEnabled("paid");
        f.spawn(Map.of("userId", "user-2")).getFeatureEvaluations(Map.of(), List.of("paid"));
        f.spawn(Map.of("userId", "user-2")).getVariableEvaluations(Map.of(), List.of("theme"), null);

        assertEquals(List.of(
            "flag paid rule bulk",
            "variable theme variable_default bulk",
            "flag paid rule application",
            "flag paid rule bulk",
            "variable theme variable_default bulk"), seen);
    }

    @Test
    void seesABulkReadAsBulkEvenWhenAModuleReturnsNewOptions() {
        List<String> seen = new ArrayList<>();
        Featurevisor f = setup(
            new FeaturevisorModule("fresh").beforeEvaluation(options -> {
                // New options, which carry nothing of the call's own.
                EvaluateOptions fresh = new EvaluateOptions(options.getType(), options.getFeatureKey(), options.getVariableKey());
                fresh.setContext(options.getContext());
                fresh.setGlobalVariable(options.isGlobalVariable());
                fresh.setDiagnostics(options.getDiagnostics());
                fresh.setModulesManager(options.getModulesManager());
                fresh.setInstanceEvaluationDataProvider(options.getInstanceEvaluationDataProvider());
                return fresh;
            }),
            observer(seen)).f;

        f.getFeatureEvaluations(Map.of(), List.of("paid"));

        assertEquals(List.of("flag paid rule bulk"), seen);
    }

    @Test
    void doesNotChangeTheCallersOptionsToMarkABulkRead() {
        List<String> seen = new ArrayList<>();
        Featurevisor f = setup(observer(seen)).f;
        Featurevisor.OverrideOptions options = new Featurevisor.OverrideOptions();

        f.getFeatureEvaluations(Map.of(), List.of("paid"), options);
        f.isEnabled("paid", Map.of(), options);

        assertEquals(List.of("flag paid rule bulk", "flag paid rule application"), seen);
    }

    @Test
    void readsTheObserversWhenObservingBeginsSoOneRemovedDuringAfterEvaluationDoesNotObserve() {
        List<String> calls = new ArrayList<>();
        AtomicReference<Featurevisor> instance = new AtomicReference<>();
        Featurevisor f = setup(
            new FeaturevisorModule("remover").afterEvaluation((evaluation, options) -> {
                instance.get().removeModule("removed");
                return evaluation;
            }),
            new FeaturevisorModule("removed")
                .close(() -> calls.add("close"))
                .observeEvaluation((evaluation, options) -> calls.add("observe"))).f;
        instance.set(f);

        f.isEnabled("paid");

        assertEquals(List.of("close"), calls);
    }

    @Test
    void seesWhatAnObserverReadsDuringABulkReadAsApplication() {
        List<String> seen = new ArrayList<>();
        AtomicReference<Featurevisor> instance = new AtomicReference<>();
        AtomicBoolean reading = new AtomicBoolean();
        Featurevisor f = setup(new FeaturevisorModule("reader").observeEvaluation((evaluation, options) -> {
            seen.add(evaluation.getType() + " " + evaluation.getKey() + " " + options.getSource());
            // The observer sees its own read too, so it reads only once.
            if (!reading.compareAndSet(false, true)) return;
            instance.get().isEnabled("paid");
            reading.set(false);
        })).f;
        instance.set(f);

        f.getFeatureEvaluations(Map.of(), List.of("paid"));

        assertEquals(List.of("flag paid bulk", "flag paid application"), seen);
    }

    @Test
    void seesAReadOnAnotherThreadDuringABulkReadAsApplication() throws Exception {
        List<String> seen = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch bulkObserved = new CountDownLatch(1);
        CountDownLatch otherDone = new CountDownLatch(1);
        AtomicBoolean waited = new AtomicBoolean();
        Featurevisor f = setup(new FeaturevisorModule("audit").observeEvaluation((evaluation, options) -> {
            seen.add(Thread.currentThread().getName() + " " + evaluation.getKey() + " " + options.getSource());
            // The bulk read waits, mid read, for the other thread's read to finish.
            if (options.getSource().equals(ObserveEvaluationOptions.SOURCE_BULK) && waited.compareAndSet(false, true)) {
                bulkObserved.countDown();
                try {
                    assertTrue(otherDone.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        })).f;
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<?> bulk = threads.submit(() -> {
                Thread.currentThread().setName("bulk");
                f.getFeatureEvaluations(Map.of(), List.of("paid", "checkout"));
            });
            assertTrue(bulkObserved.await(10, TimeUnit.SECONDS));
            Future<?> other = threads.submit(() -> {
                Thread.currentThread().setName("other");
                f.isEnabled("paid");
                otherDone.countDown();
            });
            other.get(10, TimeUnit.SECONDS);
            bulk.get(10, TimeUnit.SECONDS);
        } finally {
            threads.shutdownNow();
        }

        assertEquals(List.of(
            "bulk paid bulk",
            "other paid application",
            "bulk paid dependency",
            "bulk checkout bulk"), seen);
    }

    @Test
    void observesFromManyThreadsWithEachSourceItsOwnWhileModulesChange() throws Exception {
        Map<String, List<String>> sources = new java.util.concurrent.ConcurrentHashMap<>();
        Featurevisor f = setup(new FeaturevisorModule("audit").observeEvaluation((evaluation, options) ->
            sources.computeIfAbsent(Thread.currentThread().getName(), name -> Collections.synchronizedList(new ArrayList<>()))
                .add(options.getSource()))).f;
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> work = new ArrayList<>();
        try {
            for (int index = 0; index < threads; index++) {
                boolean bulk = index % 2 == 0;
                String name = (bulk ? "bulk-" : "single-") + index;
                work.add(pool.submit(() -> {
                    Thread.currentThread().setName(name);
                    start.await();
                    for (int round = 0; round < 200; round++) {
                        if (bulk) f.getFeatureEvaluations(Map.of(), List.of("paid", "plain"));
                        else f.isEnabled("paid");
                    }
                    return null;
                }));
            }
            // Modules come and go meanwhile, so the observers' list is rebuilt under the readers.
            start.countDown();
            for (int round = 0; round < 200; round++) {
                Runnable remove = f.addModule(new FeaturevisorModule("churn-" + round)
                    .observeEvaluation((evaluation, options) -> { }));
                remove.run();
            }
            for (Future<?> future : work) future.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        for (Map.Entry<String, List<String>> thread : sources.entrySet()) {
            String expected = thread.getKey().startsWith("bulk-") ? "bulk" : "application";
            assertTrue(thread.getValue().stream().allMatch(expected::equals), thread.getKey());
        }
        assertEquals(threads, sources.size());
    }

    @Test
    void seesWhatAfterEvaluationReturnedAndErrorsWhichAfterEvaluationNeverGets() {
        List<String> after = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        Featurevisor f = setup(new FeaturevisorModule("kill switch")
            .beforeEvaluation(options -> {
                if (Evaluation.TYPE_FLAG.equals(options.getType()) && "plain".equals(options.getFeatureKey())) {
                    throw new IllegalStateException("boom");
                }
                return options;
            })
            .afterEvaluation((evaluation, options) -> {
                after.add(evaluation.getType() + " " + evaluation.getKey());
                return Evaluation.TYPE_FLAG.equals(evaluation.getType()) ? evaluation.copy().enabled(false) : evaluation;
            })
            .observeEvaluation((evaluation, options) -> seen.add(seen(evaluation, options) + " " + evaluation.getEnabled()))).f;

        assertFalse(f.isEnabled("paid"));
        assertFalse(f.isEnabled("plain"));

        assertEquals(List.of("flag paid"), after);
        assertEquals(List.of("flag paid rule application false", "flag plain error application null"), seen);
    }

    @Test
    void observesADependencyReadTwiceOnceWhenTheContextHoldsDates() {
        List<String> seen = new ArrayList<>();
        Setup setup = setup(observer(seen));
        java.sql.Timestamp timestamp = new java.sql.Timestamp(0);
        timestamp.setNanos(123456789);
        List<Object> dates = List.of(new java.util.Date(0), timestamp, new java.sql.Date(0), java.time.Instant.EPOCH,
            java.time.OffsetDateTime.parse("2026-12-09T10:00:00+01:00"), java.time.ZonedDateTime.parse("2026-12-09T10:00:00+01:00[Europe/Amsterdam]"));

        for (Object date : dates) {
            seen.clear();
            Map<String, Object> context = Map.of("signedUpAt", date);
            assertTrue(setup.f.isEnabled("twice", context));
            Evaluation evaluation = setup.api.evaluate(new PackageEvaluationRequest("test", "first").context(context), scope ->
                new PackageAnswer("answered", Map.of("matched", scope.matchConditions(List.of(Map.of("feature", "paid")))
                    && scope.matchConditions(List.of(Map.of("feature", "paid"))))));
            assertEquals(Map.of("matched", true), evaluation.getDetails());

            assertEquals(List.of(
                "flag paid rule dependency",
                "flag twice rule application",
                "flag paid rule dependency",
                "test first answered application"), seen, String.valueOf(date.getClass()));
        }
    }

    @Test
    void observesADependencyReadTwiceOnceWhenTheContextHoldsNumbersJsonCannotWrite() {
        List<String> seen = new ArrayList<>();
        Setup setup = setup(observer(seen));
        List<Object> numbers = List.of(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -0.0,
            Float.NaN, Float.NEGATIVE_INFINITY, -0.0f);

        for (Object number : numbers) {
            seen.clear();
            Map<String, Object> context = Map.of("score", number, "nested", Map.of("score", number));
            assertTrue(setup.f.isEnabled("twice", context));
            Evaluation evaluation = setup.api.evaluate(new PackageEvaluationRequest("test", "first").context(context), scope ->
                new PackageAnswer("answered", Map.of("matched", scope.matchConditions(List.of(Map.of("feature", "paid")))
                    && scope.matchConditions(List.of(Map.of("feature", "paid"))))));
            assertEquals(Map.of("matched", true), evaluation.getDetails());

            assertEquals(List.of(
                "flag paid rule dependency",
                "flag twice rule application",
                "flag paid rule dependency",
                "test first answered application"), seen, number + " " + number.getClass().getSimpleName());
        }
    }

    @Test
    void observesAFailedGetterWithTheContextAfterBeforeEvaluationAndTheKeyAModuleRedirectedTo() {
        List<String> seen = new ArrayList<>();
        Featurevisor f = setup(new FeaturevisorModule("redirect")
            .beforeEvaluation(options -> {
                Map<String, Object> context = new HashMap<>(options.getContext());
                context.put("region", "eu");
                String feature = options.getFeatureKey();
                String redirected = "toLoop".equals(feature) ? "loop" : "toPaid".equals(feature) ? "paid" : feature;
                return options.copy().featureKey(redirected).context(context);
            })
            .afterEvaluation((evaluation, options) -> {
                if ("paid".equals(evaluation.getFeatureKey()) && options.getDependencyOf() == null) throw new IllegalStateException("after failed");
                return evaluation;
            })
            .observeEvaluation((evaluation, options) ->
                seen.add(evaluation.getKey() + " " + evaluation.getReason() + " " + options.getContext().get("region")))).f;

        // A cycle in the feature redirected to, and afterEvaluation failing on the one redirected to.
        assertFalse(f.isEnabled("toLoop"));
        assertFalse(f.isEnabled("toPaid"));

        assertEquals(List.of("loop error eu", "paid error eu"), seen);
    }

    @Test
    void appliesBeforeEvaluationWholeOrNotAtAllSoAThrowLeavesNoneOfThePhasesChanges() {
        List<String> seen = new ArrayList<>();
        List<FeaturevisorDiagnostic> errors = Collections.synchronizedList(new ArrayList<>());
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile("1"))
            .logLevel(FeaturevisorLogLevel.ERROR)
            .context(Map.of("userId", "user-1"))
            .onDiagnostic(errors::add));
        AtomicReference<FeaturevisorModuleApi> api = new AtomicReference<>();
        f.addModule(new FeaturevisorModule("redirect").beforeEvaluation(options -> {
            Map<String, Object> context = new HashMap<>(options.getContext());
            context.put("region", "eu");
            EvaluateOptions next = options.copy().context(context);
            return "paid".equals(options.getFeatureKey()) ? next.featureKey("checkout") : next;
        }));
        f.addModule(new FeaturevisorModule("broken").beforeEvaluation(options -> {
            if ("checkout".equals(options.getFeatureKey()) || "first".equals(options.getKey())) throw new IllegalStateException("broken");
            return options;
        }));
        f.addModule(new FeaturevisorModule("audit")
            .setup(api::set)
            .observeEvaluation((evaluation, options) ->
                seen.add(evaluation.getKey() + " " + evaluation.getReason() + " " + options.getContext().get("region"))));

        Evaluation evaluation = f.evaluateFlag("paid");
        Evaluation answered = api.get().evaluate(new PackageEvaluationRequest("test", "first"), scope -> new PackageAnswer("answered"));

        assertEquals("paid", evaluation.getFeatureKey());
        assertEquals("paid", errors.get(0).getDetails().get("featureKey"));
        assertEquals(Evaluation.REASON_ERROR, answered.getReason());
        assertEquals(List.of("paid error null", "first error null"), seen);
    }

    @Test
    void namesAFailedEvaluationAsASuccessfulOneWouldBeInItsDiagnosticToo() {
        List<FeaturevisorDiagnostic> errors = Collections.synchronizedList(new ArrayList<>());
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile("1"))
            .logLevel(FeaturevisorLogLevel.ERROR)
            .onDiagnostic(errors::add));
        f.addModule(new FeaturevisorModule("redirect").beforeEvaluation(options ->
            "paid".equals(options.getFeatureKey()) ? options.copy().featureKey("loop") : options));

        Evaluation evaluation = f.evaluateFlag("paid");

        assertEquals(Evaluation.REASON_ERROR, evaluation.getReason());
        assertEquals("loop", evaluation.getKey());
        assertEquals("loop", evaluation.getFeatureKey());
        assertEquals("loop", errors.get(0).getDetails().get("featureKey"));
    }

    @Test
    void failsAGetterForAnyErrorAModuleThrowsAndPassesTheJvmsOwnFailuresOn() {
        List<String> seen = new ArrayList<>();
        AtomicReference<Throwable> toThrow = new AtomicReference<>();
        Setup setup = setup(new FeaturevisorModule("broken")
            .beforeEvaluation(options -> {
                Throwable thrown = toThrow.get();
                if (thrown instanceof Error) throw (Error) thrown;
                return options;
            })
            .observeEvaluation((evaluation, options) -> seen.add(evaluation.getKey() + " " + evaluation.getReason())));

        toThrow.set(new AssertionError("module assertion"));
        Evaluation failed = setup.f.evaluateFlag("paid");
        assertEquals(Evaluation.REASON_ERROR, failed.getReason());
        assertTrue(failed.getError() instanceof IllegalStateException);
        assertTrue(failed.getError().getCause() instanceof AssertionError);
        assertFalse(setup.f.isEnabled("paid"));
        Evaluation answered = setup.api.evaluate(new PackageEvaluationRequest("test", "first"), scope -> new PackageAnswer("answered"));
        assertEquals(Evaluation.REASON_ERROR, answered.getReason());
        assertTrue(answered.getError().getCause() instanceof AssertionError);
        assertEquals(List.of("paid error", "paid error", "first error"), seen);

        toThrow.set(new OutOfMemoryError("not an evaluation's"));
        assertThrows(OutOfMemoryError.class, () -> setup.f.isEnabled("paid"));
    }

    @Test
    void reportsAnObserverThatThrowsOncePerModuleAndRevisionWhileTheObserversAfterItStillSeeEveryEvaluation() {
        List<String> seen = new ArrayList<>();
        List<FeaturevisorDiagnostic> errors = new ArrayList<>();
        Setup setup = setup(
            new FeaturevisorModule("broken").observeEvaluation((evaluation, options) -> {
                if ("paid".equals(evaluation.getKey())) throw new IllegalStateException("observer failed");
            }),
            observer(seen));
        Featurevisor f = setup.f;
        f.on(FeaturevisorEventName.ERROR, details -> errors.add((FeaturevisorDiagnostic) details.get("diagnostic")));

        assertTrue(f.isEnabled("paid"));
        assertTrue(f.isEnabled("paid"));
        assertEquals("light", f.getVariable("theme"));
        assertEquals(List.of("flag paid rule application", "flag paid rule application", "variable theme variable_default application"), seen);
        assertEquals(1, setup.count("module_observer_error"));
        FeaturevisorDiagnostic reported = errors.get(0);
        assertEquals(FeaturevisorLogLevel.ERROR, reported.getLevel());
        assertEquals("broken", reported.getModuleName());
        assertEquals(Map.of("type", "flag", "key", "paid"), reported.getDetails());
        assertEquals("observer failed", ((Throwable) reported.getOriginalError()).getMessage());

        assertTrue(f.setDatafile(datafile("2"), true));
        assertTrue(f.isEnabled("paid"));
        assertEquals(2, setup.count("module_observer_error"));
    }

    /** A module kept in a static field, as Java code often keeps one, shared by instances nobody closes. */
    static final FeaturevisorModule SHARED = new FeaturevisorModule("shared").afterEvaluation((evaluation, options) -> evaluation);

    @Test
    void anUnclosedInstanceIsCollectedWhenItsModuleOutlivesIt() throws Exception {
        java.lang.ref.WeakReference<Featurevisor> weak = unclosed();
        for (int attempt = 0; attempt < 40 && weak.get() != null; attempt++) {
            System.gc();
            Thread.sleep(25);
        }
        assertNull(weak.get(), "the shared module keeps the instance, and its datafile, alive");
        // The module still works for an instance made later.
        Featurevisor f = setup(SHARED).f;
        assertTrue(f.isEnabled("paid"));
    }

    private static java.lang.ref.WeakReference<Featurevisor> unclosed() {
        Featurevisor f = setup(SHARED).f;
        f.isEnabled("paid");
        return new java.lang.ref.WeakReference<>(f);
    }

    @Test
    void aModuleSharedByTwoInstancesThatSetsItsObserverLaterObservesBoth() {
        List<String> seen = new ArrayList<>();
        FeaturevisorModule shared = new FeaturevisorModule("shared");
        Featurevisor first = setup(shared).f;
        Featurevisor second = setup(shared).f;
        first.isEnabled("paid");
        shared.setObserveEvaluation((evaluation, options) -> seen.add(evaluation.getKey()));
        first.isEnabled("paid");
        second.isEnabled("checkout");
        first.close();
        second.isEnabled("plain");

        assertEquals(List.of("paid", "paid", "checkout", "plain"), seen);
    }

    @Test
    void observesSafelyWhileAnotherThreadSetsAndUnsetsTheObserver() throws Exception {
        java.util.concurrent.atomic.AtomicInteger observed = new java.util.concurrent.atomic.AtomicInteger();
        FeaturevisorModule toggled = new FeaturevisorModule("toggled");
        Setup setup = setup(toggled);
        java.util.function.BiConsumer<Evaluation, ObserveEvaluationOptions> hook = (evaluation, options) -> observed.incrementAndGet();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        AtomicBoolean done = new AtomicBoolean();
        List<Future<?>> readers = new ArrayList<>();
        try {
            for (int index = 0; index < 3; index++) {
                readers.add(pool.submit(() -> {
                    while (!done.get()) assertTrue(setup.f.isEnabled("paid"));
                    return null;
                }));
            }
            for (int round = 0; round < 2000; round++) toggled.setObserveEvaluation(round % 2 == 0 ? hook : null);
            toggled.setObserveEvaluation(hook);
            int before = observed.get();
            setup.f.isEnabled("paid");
            assertTrue(observed.get() > before);
            done.set(true);
            for (Future<?> reader : readers) reader.get(30, TimeUnit.SECONDS);
        } finally {
            done.set(true);
            pool.shutdownNow();
        }
        assertEquals(0, setup.count("module_observer_error"));
        assertEquals(0, setup.count("evaluation_error"));
    }

    @Test
    void handsAnObserverTheCallersOwnEvaluationWithNoCopy() {
        List<Evaluation> seen = new ArrayList<>();
        Featurevisor f = setup(new FeaturevisorModule("audit").observeEvaluation((evaluation, options) -> seen.add(evaluation))).f;

        Evaluation evaluation = f.evaluateFlag("paid");

        // So an observer reads it and never changes it, as the docs say.
        assertSame(evaluation, seen.get(0));
    }

    @Test
    void observesThroughAModuleThatSetsItsObserverLaterAndStopsWhenItIsUnset() {
        List<String> seen = new ArrayList<>();
        Featurevisor f = setup().f;
        FeaturevisorModule late = new FeaturevisorModule("late");
        f.addModule(late);
        f.isEnabled("paid");
        late.setObserveEvaluation((evaluation, options) -> seen.add(seen(evaluation, options)));
        f.isEnabled("paid");
        late.setObserveEvaluation(null);
        f.isEnabled("paid");

        assertEquals(List.of("flag paid rule application"), seen);
    }

    @Test
    void setsKeyOnEveryEvaluationTheFeatureReadARedirectedOneIncludedAndAGlobalVariablesOwn() {
        Featurevisor f = setup(new FeaturevisorModule("redirect").beforeEvaluation(options ->
            Evaluation.TYPE_FLAG.equals(options.getType()) && "old".equals(options.getFeatureKey())
                ? options.copy().featureKey("paid")
                : options)).f;

        assertEquals("paid", f.evaluateFlag("paid").getKey());
        assertEquals("paid", f.evaluateFlag("old").getKey());
        assertEquals("plain", f.evaluateVariation("plain").getKey());
        assertEquals("plain", f.evaluateVariable("plain", "limit").getKey());
        assertEquals("theme", f.evaluateVariable("theme").getKey());
        Evaluation missing = f.evaluateFlag("missing");
        assertEquals("missing", missing.getKey());
        assertEquals(Evaluation.REASON_FEATURE_NOT_FOUND, missing.getReason());
        Evaluation failed = f.evaluateFlag("loop");
        assertEquals("loop", failed.getKey());
        assertEquals(Evaluation.REASON_ERROR, failed.getReason());
    }

    @Test
    void setsKeyInEveryDiagnosticsEvaluationAValueGettersIncluded() {
        List<Object> keys = new ArrayList<>();
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile("1"))
            .logLevel(FeaturevisorLogLevel.WARN)
            .onDiagnostic(diagnostic -> {
                Object evaluation = diagnostic.getDetails() == null ? null : diagnostic.getDetails().get("evaluation");
                if (evaluation instanceof Evaluation) keys.add(diagnostic.getCode() + " " + ((Evaluation) evaluation).getKey());
            }));

        assertFalse(f.isEnabled("missing"));
        assertEquals("old", f.getVariable("legacy"));
        assertFalse(f.isEnabled("loop"));

        assertEquals(List.of("feature_not_found missing", "deprecated_variable legacy", "evaluation_error loop"), keys);
    }

    @Test
    void writesAPackageEvaluationsOwnTypeAndKeyAsJson() throws Exception {
        Setup setup = setup();
        Evaluation evaluation = setup.api.evaluate(new PackageEvaluationRequest("schema", "signUp"),
            scope -> new PackageAnswer("valid", Map.of("valid", true, "issues", List.of())));

        JsonNode written = JSON.valueToTree(evaluation);
        assertEquals("schema", written.get("type").asText());
        assertEquals("signUp", written.get("key").asText());
        assertEquals("valid", written.get("reason").asText());
        assertTrue(written.get("details").get("valid").asBoolean());
        assertTrue(written.get("featureKey").isNull());
        // And reads back as the package's.
        Evaluation read = JSON.treeToValue(written, Evaluation.class);
        assertEquals("schema", read.getType());
        assertEquals("signUp", read.getKey());
        assertEquals("valid", read.getReason());
        assertEquals(evaluation.getDetails(), read.getDetails());
        // A copy keeps the package's key and answer.
        assertEquals("signUp", evaluation.copy().getKey());
        assertSame(evaluation.getDetails(), evaluation.copy().getDetails());
    }

    // evaluate and read

    @Test
    void evaluateAnswersThroughEveryPhaseWithAnEvaluationBuiltFromTheCallbacksAnswer() {
        List<String> calls = new ArrayList<>();
        List<ObserveEvaluationOptions> seen = new ArrayList<>();
        List<Evaluation> observed = new ArrayList<>();
        Setup setup = setup(new FeaturevisorModule("phases")
            .beforeEvaluation(options -> {
                calls.add("before " + options.getType());
                Map<String, Object> context = new HashMap<>(options.getContext());
                context.put("region", "eu");
                return options.copy().context(context);
            })
            .afterEvaluation((evaluation, options) -> {
                calls.add("after " + evaluation.getType());
                return evaluation;
            })
            .observeEvaluation((evaluation, options) -> {
                calls.add("observe " + evaluation.getType());
                observed.add(evaluation);
                seen.add(options);
            }));
        Map<String, Object> details = new HashMap<>();
        PackageAnswer shared = new PackageAnswer("answered", details);

        Evaluation evaluation = setup.api.evaluate(new PackageEvaluationRequest("test", "first").context(Map.of("plan", "pro")),
            scope -> {
                calls.add("callback");
                details.put("value", List.of(scope.getContext().get("region"), scope.getContext().get("plan"), scope.matchConditions("*")));
                return shared;
            });

        assertEquals("test", evaluation.getType());
        assertEquals("first", evaluation.getKey());
        assertEquals("answered", evaluation.getReason());
        assertEquals(Map.of("value", List.of("eu", "pro", true)), evaluation.getDetails());
        assertNull(evaluation.getFeatureKey());
        assertNull(evaluation.getError());
        assertEquals(List.of("before test", "callback", "after test", "observe test"), calls);
        assertEquals(List.of(evaluation), observed);
        assertEquals(ObserveEvaluationOptions.SOURCE_APPLICATION, seen.get(0).getSource());
        assertEquals("eu", seen.get(0).getContext().get("region"));
        assertEquals("pro", seen.get(0).getContext().get("plan"));
        // A shared answer stays the package's own: the evaluation is a new value.
        Evaluation again = setup.api.evaluate(new PackageEvaluationRequest("test", "second"), scope -> shared);
        assertEquals("second", again.getKey());
        assertFalse(again == evaluation);
    }

    @Test
    void aFailedDependencyFailsTheAnswerOnceEvenWhenTheCallbackCatchesIt() {
        List<String> seen = new ArrayList<>();
        Setup setup = setup(observer(seen));
        List<String> later = new ArrayList<>();

        Evaluation evaluation = setup.api.evaluate(new PackageEvaluationRequest("test", "first"), scope -> {
            try {
                scope.matchConditions(List.of(Map.of("feature", "loop")));
            } catch (RuntimeException failed) {
                // A package that catches broadly cannot answer in part.
            }
            try {
                scope.matchConditions("*");
            } catch (RuntimeException failed) {
                later.add(failed.getMessage());
            }
            return new PackageAnswer("answered");
        });

        assertEquals(Evaluation.REASON_ERROR, evaluation.getReason());
        assertEquals("first", evaluation.getKey());
        assertTrue(evaluation.getError().getMessage().contains("Circular dependency"));
        assertEquals(List.of(evaluation.getError().getMessage()), later);
        assertEquals(1, setup.count("evaluation_error"));
        assertEquals(List.of("test first error application"), seen);
    }

    @Test
    void anExceptionInTheCallbackInBeforeEvaluationOrInAfterEvaluationAnswersErrorObserved() {
        List<String> seen = new ArrayList<>();
        AtomicReference<String> failIn = new AtomicReference<>("");
        Setup setup = setup(observer(seen)
            .beforeEvaluation(options -> {
                if (failIn.get().equals("before")) throw new IllegalStateException("before failed");
                return options;
            })
            .afterEvaluation((evaluation, options) -> {
                if (failIn.get().equals("after")) throw new IllegalStateException("after failed");
                return evaluation;
            }));
        List<String> answers = new ArrayList<>();
        AtomicBoolean called = new AtomicBoolean();

        for (String phase : List.of("callback", "before", "after")) {
            failIn.set(phase);
            called.set(false);
            Evaluation evaluation = setup.api.evaluate(new PackageEvaluationRequest("test", "first"), scope -> {
                called.set(true);
                if (phase.equals("callback")) throw new IllegalStateException("callback failed");
                return new PackageAnswer("answered");
            });
            answers.add(evaluation.getReason() + " " + evaluation.getError().getMessage() + " " + called.get());
        }

        // A module that failed before the callback leaves it uncalled.
        assertEquals(List.of("error callback failed true", "error before failed false", "error after failed true"), answers);
        assertEquals(3, setup.count("evaluation_error"));
        assertEquals(List.of("test first error application", "test first error application", "test first error application"), seen);
    }

    @Test
    void evaluateAnswersErrorWhenTheCallbackAnswersNoReasonAsOneWrittenForReadWould() {
        List<String> seen = new ArrayList<>();
        Setup setup = setup(observer(seen));

        Evaluation unanswered = setup.api.evaluate(new PackageEvaluationRequest("test", "first"), scope -> null);
        Evaluation reasonless = setup.api.evaluate(new PackageEvaluationRequest("test", "first"), scope -> new PackageAnswer(null));

        for (Evaluation evaluation : List.of(unanswered, reasonless)) {
            assertEquals(Evaluation.REASON_ERROR, evaluation.getReason());
            assertTrue(evaluation.getError() instanceof IllegalStateException);
            assertTrue(evaluation.getError().getMessage().contains("use read"), evaluation.getError().getMessage());
        }
        assertEquals(2, setup.count("evaluation_error"));
        assertEquals(List.of("test first error application", "test first error application"), seen);
    }

    @Test
    void evaluateTreatsAnAnsweredErrorAsAThrownOneSoItHasAnErrorAndAfterEvaluationNeverGetsIt() {
        List<String> seen = new ArrayList<>();
        List<String> after = new ArrayList<>();
        Setup setup = setup(observer(seen).afterEvaluation((evaluation, options) -> {
            after.add(evaluation.getReason());
            return evaluation;
        }));

        Evaluation evaluation = setup.api.evaluate(new PackageEvaluationRequest("test", "first"),
            scope -> new PackageAnswer(Evaluation.REASON_ERROR, Map.of()));

        assertEquals(Evaluation.REASON_ERROR, evaluation.getReason());
        assertTrue(evaluation.getError().getMessage().contains("Throw the error instead"));
        assertNull(evaluation.getDetails());
        assertEquals(1, setup.count("evaluation_error"));
        assertEquals(List.of(), after);
        assertEquals(List.of("test first error application"), seen);
    }

    @Test
    void evaluateAnswersErrorWithAnExceptionForAnErrorTheCallbackThrows() {
        Setup setup = setup();

        Evaluation evaluation = setup.api.evaluate(new PackageEvaluationRequest("test", "first"), scope -> {
            throw new AssertionError("callback assertion");
        });

        assertEquals(Evaluation.REASON_ERROR, evaluation.getReason());
        assertTrue(evaluation.getError() instanceof IllegalStateException);
        assertEquals("callback assertion", evaluation.getError().getCause().getMessage());
        assertEquals(1, setup.count("evaluation_error"));
    }

    @Test
    void evaluateAnswersErrorForAStackOverflowInAConditionAndThrowsTheSameFailureAfter() {
        Setup setup = setup();
        ConditionReader deep = path -> {
            throw new StackOverflowError();
        };
        List<String> failures = new ArrayList<>();

        Evaluation evaluation = setup.api.evaluate(new PackageEvaluationRequest("test", "first"), scope -> {
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    scope.matchConditions(Map.of("input", "email", "operator", "exists"), Map.of("input", deep));
                } catch (RuntimeException failed) {
                    failures.add(failed.getMessage());
                }
            }
            return new PackageAnswer("answered");
        });

        assertEquals(Evaluation.REASON_ERROR, evaluation.getReason());
        assertEquals("Evaluation dependency depth exceeded the available thread stack", evaluation.getError().getMessage());
        assertEquals(List.of(evaluation.getError().getMessage(), evaluation.getError().getMessage()), failures);
        assertEquals(1, setup.count("evaluation_error"));
    }

    @Test
    void readReturnsTheCallbacksResultAsReleasedWithNoAfterEvaluationAndNothingObserved() {
        List<String> calls = new ArrayList<>();
        Setup setup = setup(new FeaturevisorModule("audit")
            .afterEvaluation((evaluation, options) -> {
                calls.add("after");
                return evaluation;
            })
            .observeEvaluation((evaluation, options) -> calls.add("observe")));

        Map<String, Object> result = setup.api.read(new PackageEvaluationRequest("schema", "signUp").context(Map.of("region", "eu")),
            scope -> Map.of("matched", scope.matchConditions("*"), "region", scope.getContext().get("region")));

        assertEquals(Map.of("matched", true, "region", "eu"), result);
        assertEquals(List.of(), calls);
    }

    @Test
    void readFailsOnlyTheConditionThatFailedWithOneEvaluationError() {
        Setup setup = setup();

        List<Boolean> result = setup.api.read(new PackageEvaluationRequest("test", "first"), scope -> List.of(
            scope.matchConditions(List.of(Map.of("feature", "loop"))),
            scope.matchConditions("*")));

        assertEquals(List.of(false, true), result);
        assertEquals(1, setup.count("evaluation_error"));
    }

    @Test
    void evaluateAnswersWhenAModuleReturnsOptionsOfItsOwnAndFailsWhereTheyCannotAnswer() {
        List<String> seen = new ArrayList<>();
        // A module outside the SDK's package can only build options without the instance's internals.
        Setup setup = setup(new FeaturevisorModule("fresh").beforeEvaluation(options -> {
            EvaluateOptions fresh = new EvaluateOptions(options.getType(), options.getFeatureKey(), options.getVariableKey());
            fresh.setContext(options.getContext());
            return fresh;
        }), observer(seen));

        // A getter needs the datafile its options lack, so it fails.
        assertEquals(Evaluation.REASON_ERROR, setup.f.evaluateFlag("paid").getReason());
        // The package's phases take the instance's modules, so a callback that reads nothing answers.
        Evaluation answered = setup.api.evaluate(new PackageEvaluationRequest("test", "first"), scope -> new PackageAnswer("answered"));
        assertEquals("answered", answered.getReason());
        // And one whose conditions need the datafile fails, rather than throwing.
        Evaluation failed = setup.api.evaluate(new PackageEvaluationRequest("test", "first"),
            scope -> new PackageAnswer(scope.matchConditions(List.of(Map.of("feature", "paid"))) ? "matched" : "unmatched"));
        assertEquals(Evaluation.REASON_ERROR, failed.getReason());
        assertEquals(List.of("flag paid error application", "test first answered application", "test first error application"), seen);
    }

    @Test
    void anAfterEvaluationThatReturnsNullFailsTheEvaluationAGettersAndAPackagesAlike() {
        List<String> seen = new ArrayList<>();
        Setup setup = setup(new FeaturevisorModule("forgetful").afterEvaluation((evaluation, options) -> null), observer(seen));

        Evaluation flag = setup.f.evaluateFlag("paid");
        assertEquals(Evaluation.REASON_ERROR, flag.getReason());
        assertEquals("afterEvaluation of forgetful returned no evaluation", flag.getError().getMessage());
        assertNull(setup.f.getVariable("theme"));
        Evaluation evaluation = setup.api.evaluate(new PackageEvaluationRequest("test", "first"), scope -> new PackageAnswer("answered"));

        assertEquals(Evaluation.REASON_ERROR, evaluation.getReason());
        assertEquals("afterEvaluation of forgetful returned no evaluation", evaluation.getError().getMessage());
        assertEquals(3, setup.count("evaluation_error"));
        assertEquals(List.of("flag paid error application", "variable theme error application", "test first error application"), seen);
    }

    @Test
    void readGoesOnAfterABeforeEvaluationThatThrowsWithTheOptionsFromBefore() {
        Setup setup = setup(new FeaturevisorModule("broken").beforeEvaluation(options -> {
            throw new IllegalStateException("before failed");
        }));

        Object region = setup.api.read(new PackageEvaluationRequest("test", "first").context(Map.of("region", "eu")),
            scope -> scope.matchConditions("*") ? scope.getContext().get("region") : null);

        assertEquals("eu", region);
        assertEquals(1, setup.count("evaluation_error"));
    }

    // Since the catch-up: 634f35df, 447301bf, db08073c, 3ca2d333

    @Test
    void anEvaluationThatFailsWhileEvaluatingNeverReachesAfterEvaluationKeepsTheDefaultsAndReportsOnce() {
        List<String> seen = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        List<String> after = new ArrayList<>();
        Setup setup = setup(new FeaturevisorModule("bucketing")
            .bucketKey(options -> {
                throw new IllegalStateException("bucketKey failed");
            })
            .afterEvaluation((evaluation, options) -> {
                after.add(evaluation.getType() + " " + evaluation.getKey());
                return evaluation;
            })
            .observeEvaluation((evaluation, options) -> {
                seen.add(seen(evaluation, options));
                values.add(Evaluation.TYPE_VARIATION.equals(evaluation.getType()) ? evaluation.getVariationValue()
                    : evaluation.getVariableValue());
            }));
        Featurevisor.OverrideOptions defaults = new Featurevisor.OverrideOptions()
            .defaultVariationValue("fallback")
            .defaultVariableValue(9);

        assertFalse(setup.f.isEnabled("paid"));
        assertEquals("fallback", setup.f.getVariation("plain", null, defaults));
        assertEquals(9, setup.f.getVariable("plain", "limit", null, defaults));
        Evaluation variation = setup.f.evaluateVariation("plain", null, defaults);
        assertEquals(Evaluation.REASON_ERROR, variation.getReason());
        assertEquals("bucketKey failed", variation.getError().getMessage());
        assertEquals("fallback", variation.getVariationValue());
        // Without a default, nothing.
        assertNull(setup.f.getVariation("plain"));

        assertEquals(List.of(), after);
        assertEquals(List.of(
            "flag paid error application",
            "variation plain error application",
            "variable plain error application",
            "variation plain error application",
            "variation plain error application"), seen);
        assertEquals(java.util.Arrays.asList(null, "fallback", 9, "fallback", null), values);
        // A variation's or a variable's flag failed, and each read reports once.
        assertEquals(5, setup.count("evaluation_error"));
    }

    @Test
    void aBeforeEvaluationThatReturnsNullFailsTheEvaluationNamingTheModule() {
        List<String> seen = new ArrayList<>();
        Setup setup = setup(new FeaturevisorModule("forgetful").beforeEvaluation(options -> null), observer(seen));

        Evaluation flag = setup.f.evaluateFlag("paid");
        assertEquals(Evaluation.REASON_ERROR, flag.getReason());
        assertEquals("paid", flag.getKey());
        assertEquals("beforeEvaluation of forgetful returned no options", flag.getError().getMessage());
        assertNull(setup.f.getVariable("theme"));
        Evaluation evaluation = setup.api.evaluate(new PackageEvaluationRequest("test", "first"), scope -> new PackageAnswer("answered"));
        assertEquals(Evaluation.REASON_ERROR, evaluation.getReason());
        assertEquals("beforeEvaluation of forgetful returned no options", evaluation.getError().getMessage());
        // A read goes on with the options from before, as after a module that throws.
        assertEquals(true, setup.api.read(new PackageEvaluationRequest("test", "first"), scope -> scope.matchConditions("*")));

        assertEquals(4, setup.count("evaluation_error"));
        assertEquals(List.of("flag paid error application", "variable theme error application", "test first error application"), seen);
    }

    @Test
    void anEvaluationAModuleReturnsNewWithoutAKeyKeepsTheKeyBeforeAnythingObservesIt() {
        List<String> keys = new ArrayList<>();
        List<Evaluation> kept = new ArrayList<>();
        Setup setup = setup(new FeaturevisorModule("rebuilder")
            .afterEvaluation((evaluation, options) -> {
                // A new evaluation naming no entry: no key, no feature key, no variable key.
                Evaluation rebuilt = new Evaluation().type(evaluation.getType()).reason(evaluation.getReason())
                    .enabled(evaluation.getEnabled()).details(evaluation.getDetails());
                if (evaluation.hasVariableValue()) rebuilt.variableValue(evaluation.getVariableValue());
                return rebuilt;
            })
            .observeEvaluation((evaluation, options) -> {
                keys.add(evaluation.getKey());
                kept.add(evaluation);
            }));

        Evaluation flag = setup.f.evaluateFlag("paid");
        Evaluation variable = setup.f.evaluateVariable("theme");
        Evaluation answered = setup.api.evaluate(new PackageEvaluationRequest("test", "first"), scope -> new PackageAnswer("answered"));

        assertEquals("paid", flag.getKey());
        assertEquals("theme", variable.getKey());
        assertEquals("first", answered.getKey());
        assertEquals(List.of("paid", "theme", "first"), keys);
        // What the observers were handed is what the caller got, unchanged since.
        assertSame(flag, kept.get(0));
        assertSame(variable, kept.get(1));
        assertSame(answered, kept.get(2));
    }

    // Lessons from the later ports and their reviews

    @Test
    void aPackagesFailuresReachEveryDiagnosticSubscriberTheCallingModulesOwnIncluded() {
        List<String> own = Collections.synchronizedList(new ArrayList<>());
        AtomicReference<FeaturevisorModuleApi> api = new AtomicReference<>();
        Setup setup = setup(new FeaturevisorModule("package").setup(moduleApi -> {
            api.set(moduleApi);
            moduleApi.onDiagnostic(diagnostic -> own.add(diagnostic.getCode() + " " + diagnostic.getMessage()),
                new FeaturevisorModuleDiagnosticOptions().logLevel(FeaturevisorLogLevel.ERROR));
        }));
        Object cycle = List.of(Map.of("feature", "loop"));

        assertEquals(Evaluation.REASON_ERROR, api.get().evaluate(new PackageEvaluationRequest("test", "first"),
            scope -> new PackageAnswer(scope.matchConditions(cycle) ? "matched" : "unmatched")).getReason());
        assertEquals(false, api.get().read(new PackageEvaluationRequest("test", "first"), scope -> scope.matchConditions(cycle)));
        assertFalse(api.get().matchConditions(cycle, Map.of(), new MatchConditionsOptions()));

        assertEquals(List.of(
            "evaluation_error Package evaluation failed",
            "evaluation_error matchConditions failed",
            "evaluation_error matchConditions failed"), own);
        assertEquals(3, setup.count("evaluation_error"));
    }

    private static Featurevisor nested(String datafile, List<String> codes, List<String> seen) {
        return Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile)
            .logLevel(FeaturevisorLogLevel.ERROR)
            .context(Map.of("userId", "user-1"))
            .onDiagnostic(diagnostic -> codes.add(diagnostic.getCode() + " "
                + (diagnostic.getDetails() == null ? null : diagnostic.getDetails().get("variableKey"))))
            .modules(List.of(observer(seen))));
    }

    @Test
    void aNestedDependencyThatCannotBeEvaluatedFailsTheCallOnceAndIsSeenThroughIt() {
        List<String> codes = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        Featurevisor f = nested("""
            {"schemaVersion":"4","revision":"1","segments":{},
             "features":{
               "unsafe":{"hash":"f1","bucketBy":"userId","traffic":[{"key":"x","conditions":[{"variable":"obj","path":["__proto__"],"operator":"equals","value":1}],"percentage":100000}]},
               "top":{"hash":"f2","bucketBy":"userId","traffic":[{"key":"x","conditions":[{"feature":"unsafe"}],"percentage":100000}]}
             },
             "variables":{"obj":{"hash":"v1","type":"object","defaultValue":{"a":1}}}}
            """, codes, seen);

        assertFalse(f.isEnabled("top"));
        assertEquals(List.of("evaluation_error null"), codes);
        assertEquals(List.of("variable obj variable_default dependency", "flag top error application"), seen);
    }

    @Test
    void aNestedCompositionThatCannotBeReadFailsTheOuterCallOnce() {
        List<String> codes = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        Featurevisor f = nested("""
            {"schemaVersion":"4","revision":"1","segments":{},"features":{},
             "variables":{
               "base":{"hash":"b","type":"string","defaultValue":"x"},
               "inner":{"hash":"i","type":"object","compose":[{"key":"__proto__","variable":"base"}]},
               "outer":{"hash":"o","type":"object","compose":[{"key":"a","variable":"inner"}]}}}
            """, codes, seen);

        Evaluation outer = f.evaluateVariable("outer");
        assertEquals(Evaluation.REASON_ERROR, outer.getReason());
        assertEquals("Invalid composition property", outer.getError().getMessage());
        assertEquals(List.of("evaluation_error outer"), codes);
        // The variable whose composition cannot be read is seen through what read it.
        assertEquals(List.of("variable outer error application"), seen);
        // Read on its own, it fails once too.
        assertEquals(Evaluation.REASON_ERROR, f.evaluateVariable("inner").getReason());
        assertEquals(List.of("evaluation_error outer", "evaluation_error inner"), codes);
    }

    @Test
    void aModulesOwnFailureInANestedEvaluationIsObservedAsAFailedDependencyAndTheAskerGoesOn() {
        List<String> seen = new ArrayList<>();
        Setup setup = setup(new FeaturevisorModule("picky").beforeEvaluation(options -> {
            if ("paid".equals(options.getFeatureKey()) && options.getDependencyOf() != null) throw new IllegalStateException("picky");
            return options;
        }), observer(seen));

        assertFalse(setup.f.isEnabled("checkout"));
        assertEquals(List.of("flag paid error dependency", "flag checkout no_match application"), seen);
        assertEquals(1, setup.count("evaluation_error"));
    }

    @Test
    void aDiagnosticOrEventHandlerThatFailsNeverEscapesAGetterOrStopsTheObserversAfterIt() {
        List<String> seen = new ArrayList<>();
        AtomicReference<String> handled = new AtomicReference<>();
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile("1"))
            .logLevel(FeaturevisorLogLevel.ERROR)
            .context(Map.of("userId", "user-1"))
            .onDiagnostic(diagnostic -> {
                handled.set(diagnostic.getCode());
                throw new AssertionError("handler failed");
            }));
        f.on(FeaturevisorEventName.ERROR, details -> {
            throw new AssertionError("listener failed");
        });
        f.addModule(new FeaturevisorModule("failing").observeEvaluation((evaluation, options) -> {
            throw new IllegalStateException("observer failed");
        }));
        f.addModule(observer(seen));

        assertTrue(f.isEnabled("paid"));
        assertFalse(f.isEnabled("loop"));

        assertEquals(List.of("flag paid rule application", "flag loop error application"), seen);
        assertEquals("evaluation_error", handled.get());
    }

    @Test
    void holdsAModulesNameWhileItsSetupRunsSoNothingAddedMeanwhileCanTakeIt() {
        List<String> setups = new ArrayList<>();
        List<String> diagnostics = new ArrayList<>();
        AtomicReference<Featurevisor> instance = new AtomicReference<>();
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile("1"))
            .logLevel(FeaturevisorLogLevel.ERROR)
            .onDiagnostic(diagnostic -> {
                diagnostics.add(diagnostic.getCode());
                // A handler that adds a module of the name while its setup runs.
                if ("custom".equals(diagnostic.getCode())) {
                    instance.get().addModule(new FeaturevisorModule("only").setup(ignored -> setups.add("handler")));
                }
            }));
        instance.set(f);
        Runnable remove = f.addModule(new FeaturevisorModule("only").setup(api -> {
            setups.add("first");
            f.addModule(new FeaturevisorModule("only").setup(ignored -> setups.add("second")));
            api.reportDiagnostic(new FeaturevisorDiagnostic()
                .level(FeaturevisorLogLevel.ERROR)
                .code("custom")
                .message("custom"));
        }));

        assertEquals(List.of("first"), setups);
        assertEquals(List.of("duplicate_module", "custom", "duplicate_module"), diagnostics);
        assertTrue(remove != null);
    }

    @Test
    void addsOneModuleOfANameWhenManyThreadsAddItAtOnceAndSetsUpOnlyThatOne() throws Exception {
        Setup setup = setup();
        Featurevisor f = setup.f;
        int threads = 8;
        int rounds = 50;
        java.util.concurrent.atomic.AtomicInteger setUp = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger closed = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.CyclicBarrier barrier = new java.util.concurrent.CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<Runnable>> added = new ArrayList<>();
        try {
            for (int round = 0; round < rounds; round++) {
                added.clear();
                for (int index = 0; index < threads; index++) {
                    added.add(pool.submit(() -> {
                        barrier.await(10, TimeUnit.SECONDS);
                        return f.addModule(new FeaturevisorModule("same")
                            .setup(ignored -> {
                                setUp.incrementAndGet();
                                // Long enough for the other threads to reach the name while it runs.
                                try {
                                    Thread.sleep(1);
                                } catch (InterruptedException interrupted) {
                                    Thread.currentThread().interrupt();
                                }
                            })
                            .close(closed::incrementAndGet));
                    }));
                }
                List<Runnable> removers = new ArrayList<>();
                for (Future<Runnable> future : added) {
                    Runnable remove = future.get(10, TimeUnit.SECONDS);
                    if (remove != null) removers.add(remove);
                }
                assertEquals(1, removers.size(), "round " + round);
                removers.get(0).run();
            }
        } finally {
            pool.shutdownNow();
        }
        // The name is held while one setup runs, so the rest are refused before theirs.
        assertEquals(rounds, setUp.get());
        assertEquals(rounds, closed.get());
        assertEquals(rounds * (threads - 1), setup.count("duplicate_module"));
    }

    @Test
    void aChildsSettersKeepEveryUpdateFromManyThreadsWhileItsGettersRead() throws Exception {
        Featurevisor f = setup().f;
        ChildInstance child = f.spawn(Map.of("country", "nl"));
        int writers = 4;
        int rounds = 500;
        ExecutorService pool = Executors.newFixedThreadPool(writers + 2);
        AtomicBoolean done = new AtomicBoolean();
        List<Future<?>> work = new ArrayList<>();
        try {
            for (int reader = 0; reader < 2; reader++) {
                work.add(pool.submit(() -> {
                    int reads = 0;
                    while (!done.get() || reads == 0) {
                        child.isEnabled("twice");
                        child.getVariation("plain");
                        child.getContext();
                        reads++;
                    }
                    return reads;
                }));
            }
            List<Future<?>> writing = new ArrayList<>();
            for (int writer = 0; writer < writers; writer++) {
                String name = "writer-" + writer;
                writing.add(pool.submit(() -> {
                    for (int round = 0; round < rounds; round++) {
                        child.setContext(Map.of(name + "-" + round, round));
                        child.setStickyFeatures(Map.of(name + "-" + round, Map.of("enabled", true)));
                        child.setStickyVariables(Map.of(name + "-" + round, round));
                    }
                    return null;
                }));
            }
            for (Future<?> future : writing) future.get(60, TimeUnit.SECONDS);
            done.set(true);
            for (Future<?> future : work) future.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        // Context the child was spawned with, the instance's userId, and every key written.
        assertEquals(2 + writers * rounds, child.getContext().size());
    }

    private enum Plan { FREE, PAID }

    @Test
    void observesADependencyReadTwiceOnceWhenTheContextHoldsEnumsAndCharacters() {
        List<String> seen = new ArrayList<>();
        Featurevisor f = setup(observer(seen)).f;

        assertTrue(f.isEnabled("twice", Map.of("country", "de", "plan", Plan.PAID, "grade", 'A')));
        assertEquals(List.of("flag paid rule dependency", "flag twice rule application"), seen);
    }

    @Test
    void writesAFailedEvaluationsErrorAsItsMessageAndReadsItBack() throws Exception {
        Evaluation failed = setup().f.evaluateFlag("loop");

        JsonNode written = JSON.valueToTree(failed);
        assertEquals("error", written.get("reason").asText());
        assertEquals("Circular dependency", written.get("error").asText());
        Evaluation read = JSON.treeToValue(written, Evaluation.class);
        assertEquals("Circular dependency", read.getError().getMessage());
        assertEquals("loop", read.getKey());
        // An error written whole, as an earlier release wrote it, reads back by its message.
        Evaluation earlier = JSON.readValue("{\"type\":\"flag\",\"reason\":\"error\",\"error\":{\"message\":\"old\",\"stackTrace\":[]}}",
            Evaluation.class);
        assertEquals("old", earlier.getError().getMessage());
    }

    /**
     * Everything at once, as the Go review asked: getters, bulk reads, children, a package's
     * evaluate, while other threads set the datafile, merging and replacing, set the context and
     * sticky features, and add and remove modules whose observers throw. Each writer must make a
     * number of rounds while the readers run, and each reader checks its own observations every
     * round, so a writer starved or an observation lost or misattributed fails it.
     */
    @Test
    void staysRightWithEveryReadAndEveryChangeAtOnceFromManyThreads() throws Exception {
        Map<Thread, List<String>> observed = new java.util.concurrent.ConcurrentHashMap<>();
        List<String> diagnostics = Collections.synchronizedList(new ArrayList<>());
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile("1"))
            .logLevel(FeaturevisorLogLevel.ERROR)
            .context(Map.of("userId", "user-1"))
            .onDiagnostic(diagnostic -> diagnostics.add(diagnostic.getCode())));
        f.addModule(new FeaturevisorModule("audit").observeEvaluation((evaluation, options) ->
            observed.computeIfAbsent(Thread.currentThread(), thread -> new ArrayList<>()).add(seen(evaluation, options))));
        AtomicReference<FeaturevisorModuleApi> api = new AtomicReference<>();
        f.addModule(new FeaturevisorModule("package").setup(api::set));
        Object paid = List.of(Map.of("feature", "paid"));
        // A child every reader reads while a writer sets its context.
        ChildInstance shared = f.spawn(Map.of("country", "nl"));

        List<String> expected = List.of(
            "flag paid rule application",
            "variation plain allocated application",
            "variable theme variable_default application",
            "flag paid rule bulk", "flag plain rule bulk", "variation plain allocated bulk", "variable plain variable_default bulk",
            "variable theme variable_default bulk",
            "flag paid rule dependency", "flag twice rule application",
            "flag paid rule dependency", "flag twice rule application",
            "flag paid rule dependency", "test first matched application");

        int readers = 4;
        int minimum = 150;
        String[] writerNames = { "datafile", "context", "sticky", "modules" };
        java.util.concurrent.atomic.AtomicIntegerArray writes = new java.util.concurrent.atomic.AtomicIntegerArray(writerNames.length);
        java.util.concurrent.atomic.AtomicIntegerArray reads = new java.util.concurrent.atomic.AtomicIntegerArray(readers);
        AtomicBoolean done = new AtomicBoolean();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(readers + writerNames.length);
        List<Future<?>> work = new ArrayList<>();
        try {
            for (int index = 0; index < readers; index++) {
                int reader = index;
                work.add(pool.submit(() -> {
                    start.await();
                    List<String> own = observed.computeIfAbsent(Thread.currentThread(), thread -> new ArrayList<>());
                    while (!done.get() || reads.get(reader) < minimum) {
                        own.clear();
                        assertTrue(f.isEnabled("paid"));
                        assertEquals("treatment", f.getVariation("plain"));
                        assertEquals("light", f.getVariable("theme"));
                        EvaluatedFeatures bulk = f.getFeatureEvaluations(Map.of(), List.of("paid", "plain"));
                        assertEquals("treatment", bulk.getValue().get("plain").getVariation());
                        assertEquals(Map.of("theme", "light"), f.getVariableEvaluations(Map.of(), List.of("theme"), null));
                        ChildInstance child = f.spawn(Map.of("country", "nl"));
                        child.setContext(Map.of("reader", reader));
                        assertTrue(child.isEnabled("twice"));
                        child.close();
                        assertTrue(shared.isEnabled("twice"));
                        Evaluation answered = api.get().evaluate(new PackageEvaluationRequest("test", "first"),
                            scope -> new PackageAnswer(scope.matchConditions(paid) ? "matched" : "unmatched"));
                        assertEquals("matched", answered.getReason());
                        assertEquals(expected, own, "reader " + reader + ", round " + reads.get(reader));
                        reads.incrementAndGet(reader);
                    }
                    return null;
                }));
            }
            for (int index = 0; index < writerNames.length; index++) {
                int writer = index;
                work.add(pool.submit(() -> {
                    start.await();
                    for (int round = 0; !done.get(); round++) {
                        switch (writerNames[writer]) {
                            case "datafile":
                                // The same features at a new revision, replacing and merging in turn.
                                assertTrue(f.setDatafile(datafile(String.valueOf(round + 2)), round % 2 == 0));
                                break;
                            case "context":
                                f.setContext(Map.of("round", round));
                                shared.setContext(Map.of("round", round));
                                break;
                            case "sticky":
                                f.setStickyFeatures(Map.of("unrelated", Map.of("enabled", round % 2 == 0)));
                                break;
                            default:
                                Runnable remove = f.addModule(new FeaturevisorModule("churn-" + round)
                                    .beforeEvaluation(options -> options)
                                    .afterEvaluation((evaluation, options) -> evaluation)
                                    .observeEvaluation((evaluation, options) -> {
                                        throw new IllegalStateException("churning observer failed");
                                    }));
                                assertTrue(remove != null);
                                remove.run();
                        }
                        writes.incrementAndGet(writer);
                    }
                    return null;
                }));
            }
            start.countDown();
            // The readers keep reading until every writer has made its rounds while they ran.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
            while (System.nanoTime() < deadline) {
                boolean all = true;
                for (int index = 0; index < writerNames.length; index++) all &= writes.get(index) >= minimum;
                for (int index = 0; index < readers; index++) all &= reads.get(index) >= minimum;
                if (all) break;
                for (Future<?> future : work) if (future.isDone()) future.get();
                Thread.sleep(5);
            }
            done.set(true);
            for (Future<?> future : work) future.get(60, TimeUnit.SECONDS);
        } finally {
            done.set(true);
            pool.shutdownNow();
        }

        for (int index = 0; index < writerNames.length; index++) {
            assertTrue(writes.get(index) >= minimum, writerNames[index] + " wrote " + writes.get(index) + " times");
        }
        for (int index = 0; index < readers; index++) {
            assertTrue(reads.get(index) >= minimum, "reader " + index + " read " + reads.get(index) + " rounds");
        }
        // Only the churning observers failed, each reported at most once per revision.
        synchronized (diagnostics) {
            assertTrue(diagnostics.stream().allMatch("module_observer_error"::equals), diagnostics.toString());
        }
    }

    @Test
    void buildsDebugDiagnosticsOnlyForWhoeverReceivesThem() {
        List<String> received = new ArrayList<>();
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile("1"))
            .logLevel(FeaturevisorLogLevel.ERROR)
            .context(Map.of("userId", "user-1"))
            .onDiagnostic(diagnostic -> received.add("instance " + diagnostic.getCode())));
        assertTrue(f.isEnabled("paid"));
        assertEquals(List.of(), received);

        // A module's own subscription at debug receives them, with their details, while the
        // instance's level stays at error.
        Runnable remove = f.addModule(new FeaturevisorModule("debugging").setup(api -> api.onDiagnostic(diagnostic -> {
            if (diagnostic.getLevel() == FeaturevisorLogLevel.DEBUG && diagnostic.getDetails() != null) {
                received.add("module " + diagnostic.getMessage() + " " + diagnostic.getDetails().get("featureKey"));
            }
        }, new FeaturevisorModuleDiagnosticOptions().logLevel(FeaturevisorLogLevel.DEBUG))));
        assertTrue(f.isEnabled("paid"));
        assertEquals(List.of("module matched traffic paid"), received);

        remove.run();
        received.clear();
        f.setLogLevel(FeaturevisorLogLevel.DEBUG);
        assertTrue(f.isEnabled("paid"));
        assertTrue(received.contains("instance matched traffic"), received.toString());
    }

    @Test
    void keepsTheMemoForALargeContextUnderItsBoundAndChecksTheBoundBeforeWalkingOne() {
        List<String> seen = new ArrayList<>();
        Featurevisor f = setup(observer(seen)).f;
        List<String> items = new ArrayList<>();
        for (int index = 0; index < 3000; index++) items.add("item-" + index);

        // Under the bound of 4,096 values, a dependency read twice is evaluated and observed once.
        assertTrue(f.isEnabled("twice", Map.of("country", "de", "items", items,
            "nested", Map.of("plan", "paid", "tags", List.of("a", "b")))));
        assertEquals(List.of("flag paid rule dependency", "flag twice rule application"), seen);

        // Over it, the memo is off, found from the list's size before any of it is read.
        java.util.concurrent.atomic.AtomicInteger touched = new java.util.concurrent.atomic.AtomicInteger();
        List<Object> huge = new java.util.AbstractList<Object>() {
            @Override public Object get(int index) { touched.incrementAndGet(); return index; }
            @Override public int size() { return 400000; }
        };
        seen.clear();
        assertTrue(f.isEnabled("twice", Map.of("country", "de", "items", huge)));
        assertEquals(0, touched.get());
        assertEquals(List.of("flag paid rule dependency", "flag paid rule dependency", "flag twice rule application"), seen);
    }

    @Test
    void anObserverAddedDuringBeforeEvaluationObservesThatEvaluation() {
        List<String> seen = new ArrayList<>();
        AtomicReference<Featurevisor> owner = new AtomicReference<>();
        AtomicBoolean added = new AtomicBoolean();
        Featurevisor f = setup(new FeaturevisorModule("adder").beforeEvaluation(options -> {
            if (added.compareAndSet(false, true)) owner.get().addModule(observer(seen));
            return options;
        })).f;
        owner.set(f);

        // Whether to observe is read when observing begins, not when the evaluation does.
        assertTrue(f.isEnabled("paid"));
        assertEquals(List.of("flag paid rule application"), seen);
    }

    // defaults on failure

    @Test
    void aFailedVariationOrVariableAnswersTheCallsDefaultWhateverFailedInTheDetailedGettersToo() {
        Setup setup = setup(new FeaturevisorModule("failing")
            .beforeEvaluation(options -> {
                if (options.isGlobalVariable()) throw new IllegalStateException("before failed");
                return options;
            })
            .afterEvaluation((evaluation, options) -> {
                if (Evaluation.TYPE_VARIATION.equals(evaluation.getType()) || "plain".equals(evaluation.getKey())) {
                    throw new IllegalStateException("after failed");
                }
                return evaluation;
            }));
        Featurevisor f = setup.f;
        Featurevisor.OverrideOptions variation = new Featurevisor.OverrideOptions().defaultVariationValue("fallback");
        Featurevisor.OverrideOptions theme = new Featurevisor.OverrideOptions().defaultVariableValue("dark");
        Featurevisor.OverrideOptions limit = new Featurevisor.OverrideOptions().defaultVariableValue(3);

        // afterEvaluation fails a feature's variation and variable, beforeEvaluation a global variable.
        Evaluation failedVariation = f.evaluateVariation("plain", null, variation);
        assertEquals(Evaluation.REASON_ERROR, failedVariation.getReason());
        assertEquals("fallback", failedVariation.getVariationValue());
        assertEquals("fallback", f.getVariation("plain", null, variation));
        assertNull(f.getVariation("plain"));

        Evaluation failedTheme = f.evaluateVariable("theme", null, theme);
        assertEquals(Evaluation.REASON_ERROR, failedTheme.getReason());
        assertEquals("dark", failedTheme.getVariableValue());
        assertEquals("dark", f.getVariable("theme", null, theme));
        assertNull(f.getVariable("theme"));

        Evaluation failedLimit = f.evaluateVariable("plain", "limit", null, limit);
        assertEquals(Evaluation.REASON_ERROR, failedLimit.getReason());
        assertEquals(3, failedLimit.getVariableValue());
        assertEquals(3, f.getVariable("plain", "limit", null, limit));
        assertNull(f.getVariable("plain", "limit"));

        // A dependency cycle fails the call, and the default answers it.
        assertEquals("fallback", f.getVariation("loop", null, variation));

        ChildInstance child = f.spawn(Map.of("userId", "user-2"));
        assertEquals("fallback", child.getVariation("plain", null, variation));
        assertEquals("dark", child.getVariable("theme", null, theme));
        assertEquals(3, child.getVariable("plain", "limit", null, limit));
        child.close();
    }
}

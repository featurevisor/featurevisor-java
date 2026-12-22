package com.featurevisor.sdk;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** The module API's count of changes to what evaluations read. */
class ModuleGenerationTest {
    @Test
    void growsWithEveryChangeAndBeforeAListenerHearsOfIt() throws Exception {
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions().logLevel(FeaturevisorLogLevel.FATAL));
        AtomicReference<FeaturevisorModuleApi> api = new AtomicReference<>();
        f.addModule(new FeaturevisorModule("reads").setup(api::set));
        List<Long> heard = new ArrayList<>();
        for (FeaturevisorEventName event : new FeaturevisorEventName[] {FeaturevisorEventName.DATAFILE_SET,
            FeaturevisorEventName.CONTEXT_SET, FeaturevisorEventName.STICKY_FEATURES_SET, FeaturevisorEventName.STICKY_VARIABLES_SET}) {
            f.on(event, details -> heard.add(api.get().getGeneration()));
        }
        List<Runnable> changes = List.of(
            () -> f.setDatafile("{\"schemaVersion\":\"4\",\"revision\":\"1\",\"segments\":{},\"features\":{}}"),
            () -> f.setContext(Map.of("country", "nl")),
            () -> f.setStickyFeatures(Map.of()),
            () -> f.setStickyVariables(Map.of(), false),
            () -> f.addModule(new FeaturevisorModule("other")),
            () -> f.removeModule("other"));
        for (Runnable change : changes) {
            long before = api.get().getGeneration();
            int listened = heard.size();
            change.run();
            assertTrue(api.get().getGeneration() > before);
            if (heard.size() > listened) assertTrue(heard.get(listened) > before);
        }
        assertTrue(heard.size() == 4, heard.toString());
    }
}

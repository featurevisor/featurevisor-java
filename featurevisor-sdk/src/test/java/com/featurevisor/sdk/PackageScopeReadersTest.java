package com.featurevisor.sdk;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** A package's reader that calls the scope again must leave the outer call's readers as they were. */
class PackageScopeReadersTest {
    private static Map<String, Object> leaf(String input, Object value) {
        return Map.of("input", input, "operator", "equals", "value", value);
    }

    @Test
    void aNestedCallPutsBackTheReadersOfTheCallItIsIn() {
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString("{\"schemaVersion\":\"4\",\"revision\":\"1\",\"segments\":{},\"features\":{},\"variables\":{}}")
            .logLevel(FeaturevisorLogLevel.FATAL));
        AtomicReference<FeaturevisorModuleApi> api = new AtomicReference<>();
        f.addModule(new FeaturevisorModule("@featurevisor/schemas").setup(api::set));

        AtomicBoolean matched = new AtomicBoolean();
        api.get().evaluate(new PackageEvaluationRequest("schema", "x"), scope -> {
            Map<String, ConditionReader> inner = Map.of("input", path -> 1);
            // Reading a calls the scope again, as a package whose fields read other fields can.
            Map<String, ConditionReader> outer = Map.of("input", path -> {
                if (path.equals("a")) {
                    scope.matchConditions(leaf("x", 1), inner);
                    return 1;
                }
                return 2;
            });
            matched.set(scope.matchConditions(Map.of("and", List.of(leaf("a", 1), leaf("b", 2))), outer));
            return new PackageAnswer("valid");
        });
        assertEquals(true, matched.get());
    }
}

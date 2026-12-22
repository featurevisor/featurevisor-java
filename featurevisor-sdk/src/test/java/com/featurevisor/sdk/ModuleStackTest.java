package com.featurevisor.sdk;

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** Conditions that run out of stack are not answered, which is never the same as not matching. */
class ModuleStackTest {
    @Test
    void aReadThrowsRatherThanAnswerThatItsConditionsDoNotMatch() {
        Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString("{\"schemaVersion\":\"4\",\"revision\":\"1\",\"segments\":{},\"features\":{}}")
            .logLevel(FeaturevisorLogLevel.FATAL));
        FeaturevisorModuleApi[] api = new FeaturevisorModuleApi[1];
        f.addModule(new FeaturevisorModule("reads").setup(given -> api[0] = given));
        Map<String, Object> conditions = Map.of("input", "off", "operator", "equals", "value", true);
        ConditionReader overflows = path -> {
            throw new StackOverflowError();
        };
        assertThrows(RuntimeException.class, () -> api[0].read(new PackageEvaluationRequest("schema", "s"),
            scope -> scope.matchConditions(conditions, Map.of("input", overflows))));
    }
}

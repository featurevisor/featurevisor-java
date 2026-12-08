package com.featurevisor.sdk;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Datafiles and instances for the condition tests, built from maps as JSON would give them. */
final class ConditionTesting {
    private ConditionTesting() {}

    static final ObjectMapper JSON = new ObjectMapper();

    static Map<String, Object> rule(String key, Object conditions) {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("key", key);
        rule.put("conditions", conditions);
        rule.put("percentage", 100000);
        return rule;
    }

    /** A flag whose first rule holds the conditions, with a fallback rule that serves nobody. */
    static Map<String, Object> flag(Object conditions) {
        return Map.of("bucketBy", "userId",
            "traffic", List.of(rule("subject", conditions), Map.of("key", "fallback", "conditions", "*", "percentage", 0)));
    }

    /** A map that keeps its keys in the order given, as JSON does, since constructs name keys in order. */
    static Map<String, Object> ordered(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) map.put((String) pairs[index], pairs[index + 1]);
        return map;
    }

    static Map<String, Object> leaf(String attribute, String operator, Map<String, Object> valueFrom) {
        return Map.of("attribute", attribute, "operator", operator, "valueFrom", valueFrom);
    }

    static String datafile(Map<String, Object> segments, Map<String, Object> features, Map<String, Object> variables)
            throws Exception {
        Map<String, Object> datafile = new LinkedHashMap<>();
        datafile.put("schemaVersion", "4");
        datafile.put("revision", "1");
        datafile.put("segments", segments);
        datafile.put("features", features);
        datafile.put("variables", variables);
        return JSON.writeValueAsString(datafile);
    }

    static Featurevisor create(String datafile, List<FeaturevisorDiagnostic> diagnostics, FeaturevisorModule... modules) {
        return Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
            .datafileString(datafile)
            .logLevel(FeaturevisorLogLevel.WARN)
            .modules(List.of(modules))
            .onDiagnostic(diagnostic -> {
                if (diagnostic.getLevel() == FeaturevisorLogLevel.WARN || diagnostic.getLevel() == FeaturevisorLogLevel.ERROR) {
                    synchronized (diagnostics) { diagnostics.add(diagnostic); }
                }
            }));
    }

    static List<String> codes(List<FeaturevisorDiagnostic> diagnostics) {
        List<String> codes = new ArrayList<>();
        for (FeaturevisorDiagnostic diagnostic : diagnostics) codes.add(diagnostic.getCode());
        return codes;
    }
}

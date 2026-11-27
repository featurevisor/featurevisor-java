package com.featurevisor.cli;

import com.featurevisor.sdk.Featurevisor;
import java.util.List;
import java.util.Map;

/**
 * Validates a value with a schema of an instance's datafile, for the CLI's schema
 * specs. featurevisor-schemas provides it as a service, so the CLI runs schema
 * specs when that package is on the classpath, without this SDK depending on it.
 */
public interface SchemaSpecValidator {
    /**
     * The issues found, each a map of {@code path}, {@code code}, {@code mutation}
     * when a mutation set the rule, {@code message} and {@code params}, in the
     * order validation found them. Empty when the value is valid.
     */
    List<Map<String, Object>> validate(Featurevisor f, String schema, Object value);
}

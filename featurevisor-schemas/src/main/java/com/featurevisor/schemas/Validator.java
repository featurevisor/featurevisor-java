package com.featurevisor.schemas;

/** A compiled schema node: validates a value at a position, reporting into the run. */
@FunctionalInterface
interface Validator {
    Validator NONE = (value, run, at) -> {};

    void validate(Object value, Run run, Position at);
}

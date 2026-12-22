package com.featurevisor.schemas;

import java.util.Collections;
import java.util.List;

/**
 * What a form has yet to fill: every field required now, by dots with each row's index, such as
 * {@code guests.1.email}, and those of them without a value.
 */
public final class SchemaProgress {
    static final SchemaProgress NONE = new SchemaProgress(List.of(), List.of());

    private final List<String> required;
    private final List<String> missing;

    SchemaProgress(List<String> required, List<String> missing) {
        this.required = Collections.unmodifiableList(required);
        this.missing = Collections.unmodifiableList(missing);
    }

    /** Every field required now, whether it has a value or not. */
    public List<String> getRequired() { return required; }

    /** The required fields that have no value yet. */
    public List<String> getMissing() { return missing; }

    @Override
    public boolean equals(Object other) {
        return other instanceof SchemaProgress && required.equals(((SchemaProgress) other).required) && missing.equals(((SchemaProgress) other).missing);
    }

    @Override
    public int hashCode() { return 31 * required.hashCode() + missing.hashCode(); }

    @Override
    public String toString() { return "SchemaProgress{required=" + required + ", missing=" + missing + "}"; }
}

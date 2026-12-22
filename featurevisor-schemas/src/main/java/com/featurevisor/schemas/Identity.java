package com.featurevisor.schemas;

/** A key that compares by identity, for caches of the datafile's own nodes. */
final class Identity {
    final Object value;

    Identity(Object value) {
        this.value = value;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Identity && ((Identity) other).value == value;
    }

    @Override
    public int hashCode() {
        return System.identityHashCode(value);
    }
}

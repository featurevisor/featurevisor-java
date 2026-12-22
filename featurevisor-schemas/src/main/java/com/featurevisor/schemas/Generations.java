package com.featurevisor.schemas;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A cache keyed by the datafile's own nodes, in two generations. A datafile change starts a new
 * one, and a lookup that misses it moves a hit from the one before, so a node the new datafile
 * keeps stays cached, and one unused for two changes goes. Memory holds two datafiles' worth.
 */
final class Generations<V> {
    private volatile Map<Identity, V> current = new ConcurrentHashMap<>();
    private volatile Map<Identity, V> previous = new ConcurrentHashMap<>();

    V get(Identity key) {
        V found = current.get(key);
        if (found != null) return found;
        found = previous.get(key);
        if (found == null) return null;
        V existing = current.putIfAbsent(key, found);
        return existing != null ? existing : found;
    }

    V putIfAbsent(Identity key, V value) {
        V existing = current.putIfAbsent(key, value);
        return existing != null ? existing : value;
    }

    /** Replaces what is kept for a node, for a value that went stale, such as one worked out from nodes that changed. */
    void put(Identity key, V value) {
        current.put(key, value);
    }

    void next() {
        previous = current;
        current = new ConcurrentHashMap<>();
    }
}

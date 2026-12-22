package com.featurevisor.schemas;

/** The nodes a walk is inside of, compared by identity, which are few and need no table. */
final class Seen {
    private Object[] nodes = new Object[4];
    private int size;

    /** Notes a node, and says whether it was not there already. */
    boolean add(Object node) {
        for (int index = 0; index < size; index++) if (nodes[index] == node) return false;
        if (size == nodes.length) nodes = java.util.Arrays.copyOf(nodes, size * 2);
        nodes[size++] = node;
        return true;
    }

    void remove(Object node) {
        for (int index = 0; index < size; index++) {
            if (nodes[index] == node) {
                nodes[index] = nodes[--size];
                nodes[size] = null;
                return;
            }
        }
    }
}

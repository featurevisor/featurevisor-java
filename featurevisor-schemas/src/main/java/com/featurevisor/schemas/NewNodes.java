package com.featurevisor.schemas;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * The resolver a combination of a node's mutations compiles with. What the datafile wrote is kept by the
 * store, shared by every combination, and what the combination made goes when the combination does.
 */
final class NewNodes implements Resolver {
    private final Resolver store;
    /** The nodes of the node as written. */
    private final Map<Object, Boolean> written;
    private final Map<Identity, Validator> made = new ConcurrentHashMap<>();
    private Generations<Variants.Known> variants;
    /** The store's variants these were worked out beside, so they go when the store's do. */
    private Generations<Variants.Known> beside;
    private final Generations<Engine.Use> uses = new Generations<>();

    NewNodes(Resolver store, Map<Object, Boolean> written) {
        this.store = store;
        this.written = written;
    }

    /** Every object inside a node, by identity. */
    static Map<Object, Boolean> nodesOf(Object node) {
        Map<Object, Boolean> found = new IdentityHashMap<>();
        collect(node, found, 0);
        return found;
    }

    private static void collect(Object node, Map<Object, Boolean> found, int depth) {
        if (depth > 256) return;
        if (node instanceof Map) {
            if (found.put(node, Boolean.TRUE) != null) return;
            for (Object value : ((Map<?, ?>) node).values()) collect(value, found, depth + 1);
        } else if (node instanceof List) {
            for (Object item : (List<?>) node) collect(item, found, depth + 1);
        }
    }

    @Override
    public Validator compile(Object node) {
        if (!(node instanceof Map) || written.containsKey(node)) return store.compile(node);
        Identity key = new Identity(node);
        Validator validate = made.get(key);
        if (validate != null) return validate;
        validate = Engine.compileNode(node, this);
        Validator existing = made.putIfAbsent(key, validate);
        return existing != null ? existing : validate;
    }

    @Override
    public synchronized Generations<Variants.Known> variants() {
        if (beside != store.variants()) {
            beside = store.variants();
            variants = new Generations<>();
        }
        return variants;
    }

    @Override
    public int edition() {
        return store.edition();
    }

    @Override
    public Generations<Engine.Use> uses() {
        return uses;
    }

    @Override
    public Resolved resolve(String key) {
        return store.resolve(key);
    }

    @Override
    public Map<String, Object> node(String key) {
        return store.node(key);
    }

    @Override
    public void referenceTooDeep(String schema) {
        store.referenceTooDeep(schema);
    }

    @Override
    public Map<String, Object> mutated(Map<String, Object> node, String id, Supplier<Map<String, Object>> make) {
        return store.mutated(node, id, make);
    }

    @Override
    public void unsupportedPattern(String pattern) {
        store.unsupportedPattern(pattern);
    }

    @Override
    public void mutationFailed(String schema, RuntimeException error) {
        store.mutationFailed(schema, error);
    }

    @Override
    public void checkFailed(String schema, String check, String path, Throwable error) {
        store.checkFailed(schema, check, path, error);
    }

    @Override
    public void keywordUnsupported(String schema, String keyword, String format) {
        store.keywordUnsupported(schema, keyword, format);
    }

    @Override
    public String unsupportedCondition(Object conditions) {
        return store.unsupportedCondition(conditions);
    }

    @Override
    public void conditionsUnsupported(String schema, String construct) {
        store.conditionsUnsupported(schema, construct);
    }

    @Override
    public void readFailed(Keywords.Problem problem, String schema) {
        store.readFailed(problem, schema);
    }

    @Override
    public void readSkipped(String schema, String keyword, String read) {
        store.readSkipped(schema, keyword, read);
    }
}

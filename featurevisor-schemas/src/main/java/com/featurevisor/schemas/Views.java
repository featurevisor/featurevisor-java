package com.featurevisor.schemas;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Consumer;

/** What a handle's members describe with an input: rules with every matching mutation applied, at every depth. */
final class Views {
    private static final ObjectMapper JSON = new ObjectMapper();

    private Views() {}

    /**
     * Applies a node's mutations whose conditions match the value at it, in the schema's package evaluation.
     * A node whose mutations cannot be applied stays as it is, since a view describes a form and validating
     * reports the failure. A condition that fails a schema's evaluation stops the walk, since nothing after
     * it counts.
     */
    static BiFunction<Object, Object, Object> adjuster(Resolver resolve, Matcher match) {
        return (node, value) -> {
            Map<String, Object> map = Json.map(node);
            if (map == null || !Engine.hasMutations(map)) return node;
            String matched = Engine.matchingMutations(map, value, match);
            try {
                return Engine.mutatedRules(map, matched, resolve);
            } catch (RuntimeException failure) {
                return node;
            }
        };
    }

    private interface ChildMap {
        /** A child mapped: a property with its key, items and an open object's values with {@code []} or {@code *}, a branch with neither. */
        Object map(Object child, String key, String many);
    }

    /** A copy of a node with each child mapped. */
    private static Map<String, Object> mapChildren(Map<String, Object> node, ChildMap map) {
        Map<String, Object> copy = new LinkedHashMap<>(node);
        Map<String, Object> properties = Json.map(node.get("properties"));
        if (properties != null) {
            Map<String, Object> mapped = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : properties.entrySet()) {
                mapped.put(entry.getKey(), map.map(entry.getValue(), entry.getKey(), null));
            }
            copy.put("properties", mapped);
        }
        if (node.get("items") instanceof Map) copy.put("items", map.map(node.get("items"), null, "[]"));
        if (node.get("additionalProperties") instanceof Map) {
            copy.put("additionalProperties", map.map(node.get("additionalProperties"), null, "*"));
        }
        if (node.get("oneOf") instanceof List) {
            List<Object> branches = new ArrayList<>();
            for (Object branch : (List<?>) node.get("oneOf")) branches.add(map.map(branch, null, null));
            copy.put("oneOf", branches);
        }
        return copy;
    }

    /**
     * A node's subtree for a value, with the matching mutations applied at every
     * node for the value there. References are inlined, so each use of a schema,
     * such as a billing and a shipping address, resolves for its own value. Items
     * and the values of an open object resolve for no value, since each is its own.
     */
    static Object resolveTree(Object node, Object value, BiFunction<Object, Object, Object> adjust, Resolver resolve,
            List<String> seen) {
        Object current = adjust.apply(node, value);
        Map<String, Object> map = Json.map(current);
        if (map == null) return current;
        String key = Json.string(map.get("schema"));
        if (key == null) {
            return mapChildren(map, (child, name, many) -> resolveTree(child,
                many != null ? null : name != null ? Json.get(value, name) : value, adjust, resolve, seen));
        }
        Map<String, Object> target = seen.contains(key) ? null : resolve.node(key);
        if (target == null) return current;
        Map<String, Object> inner = Json.map(resolveTree(target, value, adjust, resolve, Engine.append(seen, key)));
        // The reference's own annotations win over the referenced schema's, as they do outside a view.
        Map<String, Object> result = new LinkedHashMap<>(inner);
        Map<String, Object> annotations = new LinkedHashMap<>();
        if (inner.get("annotations") instanceof Map) annotations.putAll(Json.map(inner.get("annotations")));
        if (map.get("annotations") instanceof Map) annotations.putAll(Json.map(map.get("annotations")));
        result.put("annotations", annotations);
        return result;
    }

    /** A copy of values with a value at a path, so the fields around it read as they will. {@code []} and {@code *} name no one place. */
    static Object place(Object values, List<Paths.Step> steps, Object value) {
        if (steps.isEmpty()) return value;
        Paths.Step step = steps.get(0);
        List<Paths.Step> rest = steps.subList(1, steps.size());
        if (step.kind == Paths.Kind.KEY) {
            Map<String, Object> copy = new LinkedHashMap<>();
            if (values instanceof Map) ((Map<?, ?>) values).forEach((key, item) -> copy.put(String.valueOf(key), item));
            copy.put(step.key, place(Json.get(values, step.key), rest, value));
            return copy;
        }
        if (step.kind == Paths.Kind.INDEX) {
            List<Object> list = values instanceof List ? new ArrayList<>((List<?>) values) : new ArrayList<>();
            while (list.size() <= step.index) list.add(null);
            list.set(step.index, place(list.get(step.index), rest, value));
            return list;
        }
        return values;
    }

    /** Calls back with the input paths conditions read, in {@code input} and {@code valueFrom}, through every group. */
    static void inputsOf(Object conditions, Consumer<String> found) {
        // Datafiles can carry conditions as JSON text, as features' are.
        if (conditions instanceof String) {
            String text = ((String) conditions).stripLeading();
            if (!(text.startsWith("{") || text.startsWith("[") || text.startsWith("\""))) return;
            try {
                conditions = JSON.readValue(text, Object.class);
            } catch (Exception invalid) {
                return;
            }
        }
        if (conditions instanceof List) {
            for (Object item : (List<?>) conditions) inputsOf(item, found);
            return;
        }
        Map<String, Object> map = Json.map(conditions);
        if (map == null) return;
        if (map.get("input") instanceof String) found.accept((String) map.get("input"));
        if (Json.get(map.get("valueFrom"), "input") instanceof String) found.accept((String) Json.get(map.get("valueFrom"), "input"));
        for (String group : List.of("and", "or", "not")) inputsOf(map.get(group), found);
    }

    /**
     * The fields, relative to a node, that the conditions of its mutations and
     * issues read, at any depth and through references, as {@code at} takes
     * paths: {@code accountType}, {@code address.country} or {@code items[].room}.
     */
    static List<String> readsOf(Object node, Resolver resolve) {
        List<String> reads = new ArrayList<>();
        visit(node, "", new ArrayList<>(), resolve, reads);
        return reads;
    }

    private static void visit(Object node, String at, List<String> seen, Resolver resolve, List<String> reads) {
        Map<String, Object> current = Json.map(node);
        if (current == null) return;
        for (String list : List.of("mutations", "issues")) {
            if (!(current.get(list) instanceof List)) continue;
            for (Object entry : (List<?>) current.get(list)) {
                inputsOf(Json.get(entry, "conditions"), path -> {
                    String joined = join(at, path);
                    if (!reads.contains(joined)) reads.add(joined);
                });
            }
        }
        String key = Json.string(current.get("schema"));
        if (key != null && !seen.contains(key)) {
            visit(resolve.node(key), at, Engine.append(seen, key), resolve, reads);
        }
        mapChildren(current, (child, name, many) -> {
            String path = name != null ? join(at, name) : "[]".equals(many) ? at + "[]" : many != null ? join(at, many) : at;
            visit(child, path, seen, resolve, reads);
            return child;
        });
    }

    private static String join(String at, String path) {
        return at.isEmpty() ? path : at + "." + path;
    }
}

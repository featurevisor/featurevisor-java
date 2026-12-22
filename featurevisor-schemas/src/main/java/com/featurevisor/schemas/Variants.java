package com.featurevisor.schemas;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A {@code oneOf} whose branches are objects told apart by one field, which holds another constant
 * in each, as one object for a value: the shared fields with those of the branch the value says it is.
 */
final class Variants {
    private Variants() {}

    static final class Branch {
        final Map<String, Object> node;
        final Object value;

        Branch(Map<String, Object> node, Object value) {
            this.node = node;
            this.value = value;
        }
    }

    /** The field that tells the branches apart, such as {@code method}, and the branches by the constant it holds. */
    static final class Found {
        final String key;
        final List<Branch> branches;

        Found(String key, List<Branch> branches) {
            this.key = key;
            this.branches = branches;
        }
    }

    /** What a node's branches led to, kept until one leads to another schema, with the node as it is for each choice. */
    static final class Known {
        final List<Object> nodes;
        final Found found;
        final Map<Integer, Map<String, Object>> settled = new ConcurrentHashMap<>();
        /** Whether every branch is written in place, so the nodes it leads to never change. */
        final boolean fixed;

        Known(List<Object> nodes, Found found, boolean fixed) {
            this.nodes = nodes;
            this.found = found;
            this.fixed = fixed;
        }
    }

    private static Map<String, Object> fieldsOf(Map<String, Object> node) {
        Map<String, Object> properties = Json.map(node.get("properties"));
        return properties != null ? properties : Collections.emptyMap();
    }

    /** The constant a branch's field holds, or null for a field that holds no one text, number or boolean. */
    private static Object constantAt(Map<String, Object> branch, String key, Resolver resolve) {
        Map<String, Object> fields = fieldsOf(branch);
        Map<String, Object> field = fields.containsKey(key) ? Engine.followNode(fields.get(key), resolve) : null;
        Object value = field == null ? null : field.get("const");
        return value instanceof String || value instanceof Number || value instanceof Boolean ? value : null;
    }

    private static Found find(List<Object> nodes, Resolver resolve) {
        List<Map<String, Object>> branches = new ArrayList<>();
        for (Object node : nodes) {
            Map<String, Object> map = Json.map(node);
            if (map != null && map.get("properties") instanceof Map && (map.get("type") == null || "object".equals(map.get("type")))) {
                branches.add(map);
            }
        }
        if (branches.size() < 2 || branches.size() != nodes.size()) return null;
        // In name order, so every SDK finds the same one. Lint refuses a second.
        List<String> keys = new ArrayList<>(fieldsOf(branches.get(0)).keySet());
        keys.sort(Derived::compareNames);
        for (String key : keys) {
            List<Object> values = new ArrayList<>();
            for (Map<String, Object> branch : branches) values.add(constantAt(branch, key, resolve));
            boolean distinct = true;
            for (int index = 0; distinct && index < values.size(); index++) {
                if (values.get(index) == null) distinct = false;
                for (int earlier = 0; distinct && earlier < index; earlier++) {
                    if (Json.same(values.get(earlier), values.get(index))) distinct = false;
                }
            }
            if (!distinct) continue;
            List<Branch> found = new ArrayList<>();
            for (int index = 0; index < branches.size(); index++) found.add(new Branch(branches.get(index), values.get(index)));
            return new Found(key, found);
        }
        return null;
    }

    private static Known knownOf(Map<String, Object> node, Resolver resolve) {
        if (!(node.get("oneOf") instanceof List)) return null;
        Identity key = new Identity(node);
        Generations<Known> kept = resolve.variants();
        Known known = kept.get(key);
        // Asked on every validation of the node, so branches written in place are followed once.
        if (known != null && known.fixed) return known;
        List<Object> nodes = new ArrayList<>();
        for (Object branch : (List<?>) node.get("oneOf")) nodes.add(Engine.followNode(branch, resolve));
        // A branch that is the node itself would be a variant of itself without end, which lint refuses.
        for (Object each : nodes) if (each == node) return null;
        boolean fresh = known != null && known.nodes.size() == nodes.size();
        for (int index = 0; fresh && index < nodes.size(); index++) fresh = known.nodes.get(index) == nodes.get(index);
        if (!fresh) {
            boolean fixed = true;
            for (Object branch : (List<?>) node.get("oneOf")) fixed = fixed && !(branch instanceof Map && ((Map<?, ?>) branch).get("schema") != null);
            known = new Known(nodes, find(nodes, resolve), fixed);
            kept.put(key, known);
        }
        return known;
    }

    /** The node of a variant no value has chosen yet, which takes any key only until one is chosen. */
    static final class Unchosen extends LinkedHashMap<String, Object> {
        private static final long serialVersionUID = 1L;
    }

    /** The variants a node has, or null for one that has none. */
    static Found variantsOf(Map<String, Object> node, Resolver resolve) {
        Known known = knownOf(node, resolve);
        return known == null ? null : known.found;
    }

    /** The branch a value says it is, or -1 while its field is missing or holds no branch's constant. */
    private static int chosen(Found found, Object value) {
        Object given = Json.get(value, found.key);
        for (int index = 0; index < found.branches.size(); index++) {
            if (Json.same(found.branches.get(index).value, given)) return index;
        }
        return -1;
    }

    private static List<Object> listed(Object first, Object second) {
        List<Object> list = new ArrayList<>();
        if (first instanceof List) list.addAll((List<?>) first);
        if (second instanceof List) list.addAll((List<?>) second);
        return list;
    }

    /**
     * The field that tells the variants apart, as a form offers it: a choice of every variant, with
     * what each branch's annotations say about it, under what the node itself says of the field
     * beside its {@code oneOf}.
     */
    private static Object choiceOf(Map<String, Object> node, Found found, Resolver resolve) {
        Map<String, Object> shared = Json.map(Json.get(node.get("properties"), found.key));
        if (shared != null && (shared.get("schema") != null || shared.get("enum") != null)) return shared;
        Map<String, Object> options = new LinkedHashMap<>();
        List<?> branchNodes = (List<?>) node.get("oneOf");
        for (int index = 0; index < found.branches.size(); index++) {
            Map<String, Object> said = Json.merge(Engine.annotationsOf(branchNodes.get(index), resolve));
            said.remove("order");
            if (said.isEmpty()) continue;
            Object value = found.branches.get(index).value;
            options.put(value instanceof String ? (String) value : Json.stringify(value), said);
        }
        Map<String, Object> own = shared != null ? shared : new LinkedHashMap<>();
        List<Object> values = new ArrayList<>();
        for (Branch branch : found.branches) values.add(branch.value);
        Map<String, Object> annotations = Json.merge(Collections.singletonMap("options", options), own.get("annotations"));
        // Followed, since a reference left in would lead to the first branch's constant for every branch.
        Object first = fieldsOf(found.branches.get(0).node).get(found.key);
        Map<String, Object> rules = Engine.followNode(first, resolve);
        Map<String, Object> messages = Json.merge(Json.get(rules, "messages"), Json.get(first, "messages"));
        Map<String, Object> choice = Json.merge(Json.merge(rules, Collections.singletonMap("messages", messages)), own);
        choice.put("enum", values);
        choice.put("annotations", annotations);
        choice.remove("const");
        return choice;
    }

    /** A node with one of its branches, or none, as one object: the shared fields, then the branch's own. */
    private static Map<String, Object> settle(Map<String, Object> node, Found found, int index, Resolver resolve) {
        Map<String, Object> branch = index == -1 ? new LinkedHashMap<>() : found.branches.get(index).node;
        List<Object> order = listed(Json.get(node.get("annotations"), "order"), Json.get(branch.get("annotations"), "order"));
        List<Object> required = listed(List.of(found.key), listed(node.get("required"), branch.get("required")));
        List<Object> unique = new ArrayList<>();
        for (Object key : required) if (!unique.contains(key)) unique.add(key);

        Map<String, Object> settled = index == -1 ? new Unchosen() : new LinkedHashMap<>();
        settled.put("type", "object");
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put(found.key, choiceOf(node, found, resolve));
        settled.put("properties", Json.merge(Json.merge(node.get("properties"), branch.get("properties")), choice));
        settled.put("required", unique);
        Map<String, Object> order1 = new LinkedHashMap<>();
        if (!order.isEmpty()) order1.put("order", order);
        settled.put("annotations", Json.merge(node.get("annotations"), order1));
        // Nobody can say which keys are extra before a variant is chosen.
        Object additional = index == -1 ? Boolean.TRUE : branch.get("additionalProperties") != null
            ? branch.get("additionalProperties") : node.get("additionalProperties");
        if (additional != null) settled.put("additionalProperties", additional);
        if (node.get("dependentRequired") != null || branch.get("dependentRequired") != null) {
            settled.put("dependentRequired", Json.merge(node.get("dependentRequired"), branch.get("dependentRequired")));
        }
        // The node's own messages, mutations and issues apply around its variants, and a branch's inside it.
        for (String keyword : List.of("oneOf", "messages", "issues")) {
            if (branch.get(keyword) != null) settled.put(keyword, branch.get(keyword));
        }
        if (branch.get("mutations") instanceof List) {
            List<Object> shared = listed(List.of(found.key), node.get("required"));
            List<Object> mutations = new ArrayList<>();
            for (Object each : (List<?>) branch.get("mutations")) {
                Map<String, Object> mutation = new LinkedHashMap<>(Json.map(each));
                if (mutation.get("operations") instanceof List) {
                    List<Object> operations = new ArrayList<>();
                    for (Object operation : (List<?>) mutation.get("operations")) operations.add(beside(operation, node, shared));
                    mutation.put("operations", operations);
                }
                mutations.add(mutation);
            }
            settled.put("mutations", mutations);
        }
        return settled;
    }

    /**
     * A branch's operation on the variant it is part of. One that sets or removes a whole list or map
     * of the branch's, such as its {@code required}, leaves what the node shares in place, and says
     * which keys are its own.
     */
    private static Object beside(Object each, Map<String, Object> node, List<Object> required) {
        Map<String, Object> operation = Json.map(each);
        if (operation == null) return each;
        Object op = operation.get("op");
        Object path = operation.get("path");
        Object value = operation.get("value");
        if (!(path instanceof List) || ((List<?>) path).size() != 1 || !("set".equals(op) || "remove".equals(op))) return each;
        Object keyword = ((List<?>) path).get(0);
        Map<String, Object> written = new LinkedHashMap<>();
        written.put("op", "set");
        written.put("path", path);
        if ("required".equals(keyword)) {
            List<Object> own = value instanceof List ? new ArrayList<>((List<?>) value) : new ArrayList<>();
            written.put("value", listed(required, own));
            written.put("own", own);
            return written;
        }
        if ("properties".equals(keyword) || "dependentRequired".equals(keyword)) {
            written.put("value", Json.merge(node.get((String) keyword), value));
            written.put("own", value instanceof Map ? new ArrayList<>(((Map<?, ?>) value).keySet()) : new ArrayList<>());
            return written;
        }
        return each;
    }

    /**
     * A node with variants as one object for a value: its shared fields with those of the variant the
     * value says it is, and with none of any variant before it says. Null for a node without variants.
     * The same object each time, so what is compiled from it is kept.
     */
    static Map<String, Object> variantFor(Map<String, Object> node, Object value, Resolver resolve) {
        Known known = knownOf(node, resolve);
        if (known == null || known.found == null) return null;
        return settledAt(node, known, chosen(known.found, value), resolve);
    }

    /** The first variant that has a field the variants do not share, for a path no value has chosen one for. */
    static Map<String, Object> variantWith(Map<String, Object> node, String key, Resolver resolve) {
        Known known = knownOf(node, resolve);
        if (known == null || known.found == null) return null;
        int index = -1;
        for (int each = 0; each < known.found.branches.size(); each++) {
            if (fieldsOf(known.found.branches.get(each).node).containsKey(key)) { index = each; break; }
        }
        return settledAt(node, known, index, resolve);
    }

    private static Map<String, Object> settledAt(Map<String, Object> node, Known known, int index, Resolver resolve) {
        Map<String, Object> settled = known.settled.get(index);
        if (settled == null) {
            settled = settle(node, known.found, index, resolve);
            Map<String, Object> existing = known.settled.putIfAbsent(index, settled);
            if (existing != null) settled = existing;
        }
        return settled;
    }

    /** Whether a field belongs to one of a node's variants, rather than to them all. */
    static boolean ofVariant(Map<String, Object> node, String key, Resolver resolve) {
        Found found = variantsOf(node, resolve);
        if (found == null) return false;
        for (Branch branch : found.branches) if (fieldsOf(branch.node).containsKey(key)) return true;
        return false;
    }

    /** The fields a value holds that belong only to variants it is not, such as a card's on a bank transfer. */
    static List<String> strayFields(Map<String, Object> node, Object value, Resolver resolve) {
        Found found = variantsOf(node, resolve);
        if (found == null || !(value instanceof Map)) return List.of();
        Map<String, Object> own = fieldsOf(variantFor(node, value, resolve));
        List<String> stray = new ArrayList<>();
        for (Object key : ((Map<?, ?>) value).keySet()) {
            String name = String.valueOf(key);
            if (!own.containsKey(name) && ofVariant(node, name, resolve)) stray.add(name);
        }
        return stray;
    }
}

package com.featurevisor.schemas;

import com.featurevisor.sdk.ConditionReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

/** What a handle's members describe with an input: rules with every matching mutation applied, at every depth. */
final class Views {
    private Views() {}

    /** Applies a node's mutations whose conditions match the value at it and the context. */
    @FunctionalInterface
    interface Adjust {
        Object apply(Object node, Object value);
    }

    /**
     * Applies a node's matching mutations. A node whose mutations cannot be applied stays as it is,
     * since a view describes a form and validating reports the failure. In a validation,
     * {@code failClosed}, a condition that fails is thrown on instead, so the walk stops: the value
     * fails closed, and nothing words issues the caller never gets.
     */
    static Adjust adjuster(Resolver resolve, Matcher match, boolean failClosed) {
        return (node, value) -> {
            Map<String, Object> map = Json.map(node);
            if (map == null || !Engine.hasMutations(map)) return node;
            String matched;
            try {
                matched = Engine.matchingMutations(map, value, match);
            } catch (RuntimeException failure) {
                // A condition that ran out of stack was not answered, which is never the same as not matching.
                if (failClosed || outOfStack(failure)) throw failure;
                return node;
            }
            try {
                return Engine.mutatedRules(map, matched, resolve);
            } catch (RuntimeException failure) {
                return node;
            }
        };
    }

    private static boolean outOfStack(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof StackOverflowError) return true;
        }
        return false;
    }

    static Adjust adjuster(Resolver resolve, Matcher match) {
        return adjuster(resolve, match, false);
    }

    /** Whether conditions read the value at their node, through {@code input} or a {@code valueFrom} that reads it. */
    static boolean readsInputCondition(Object conditions) {
        boolean[] found = {false};
        Engine.inputsOf(conditions, path -> found[0] = true);
        return found[0];
    }

    /**
     * A matcher for what describes a schema without an input: conditions that read the input do not match,
     * and those that read only the context, or nothing, as {@code *}, are answered.
     */
    static Matcher contextOnly(Matcher match) {
        return (conditions, input) -> !readsInputCondition(conditions) && match.match(conditions, input);
    }

    /** Whether a schema has mutations, at any depth and through references, whose conditions read the context alone. */
    static boolean contextMutates(Object node, Resolver resolve) {
        return someNode(node, resolve, each -> {
            if (!(each.get("mutations") instanceof List)) return false;
            for (Object mutation : (List<?>) each.get("mutations")) {
                if (mutation instanceof Map && !"*".equals(((Map<?, ?>) mutation).get("conditions"))
                        && !readsInputCondition(((Map<?, ?>) mutation).get("conditions"))) {
                    return true;
                }
            }
            return false;
        });
    }

    /** What a schema reads from outside its value: conditions to answer, and sources to read. */
    static final class OutsideReads {
        final List<Object> conditions = new ArrayList<>();
        final List<Map<String, Object>> sources = new ArrayList<>();
    }

    /** The parts of a source that read outside the value: an attribute or a variable, and a lookup's table and key. */
    private static void outsideSources(Object source, List<Map<String, Object>> into) {
        Map<String, Object> map = Json.map(source);
        if (map == null || map.get("input") instanceof String) return;
        if (map.get("lookup") instanceof Map) {
            Map<String, Object> lookup = Json.map(map.get("lookup"));
            if (!(lookup.get("table") instanceof Map)) outsideSources(lookup, into);
            outsideSources(map.get("key"), into);
            return;
        }
        into.add(map);
    }

    /** The leaves of conditions that read outside the value, each alone, and the sources compared with it. */
    private static void outsideLeaves(Object conditions, OutsideReads reads) {
        Object tree = Engine.conditionTree(conditions);
        if (tree instanceof List) {
            for (Object each : (List<?>) tree) outsideLeaves(each, reads);
            return;
        }
        if (tree instanceof String) {
            if (!"*".equals(tree)) reads.conditions.add(tree);
            return;
        }
        Map<String, Object> map = Json.map(tree);
        if (map == null) return;
        boolean grouped = false;
        for (String group : new String[] {"and", "or", "not"}) {
            if (map.containsKey(group)) {
                grouped = true;
                outsideLeaves(map.get(group), reads);
            }
        }
        if (grouped) return;
        Object from = map.get("valueFrom");
        if (map.get("input") instanceof String) {
            // The value's own side is the input, so only the other side reads outside.
            outsideSources(from, reads.sources);
            return;
        }
        if (from instanceof Map && ((Map<?, ?>) from).get("input") instanceof String) {
            // Compared with a field, so what the leaf's own side reads is what can change.
            Map<String, Object> source = new LinkedHashMap<>();
            if (map.get("attribute") instanceof String) {
                source.put("attribute", map.get("attribute"));
            } else if (map.get("variable") instanceof String) {
                if (map.get("feature") != null) source.put("feature", map.get("feature"));
                source.put("variable", map.get("variable"));
                source.put("path", map.get("path"));
            } else {
                return;
            }
            reads.sources.add(source);
            return;
        }
        reads.conditions.add(map);
    }

    /**
     * What a schema reads from outside its value, at any depth, through references and what its mutations write:
     * the leaves of its mutations' and issue entries' conditions, each alone, and every attribute, variable or
     * table its keywords, defaults and entries' params read. Answering them tells whether the same value could
     * validate otherwise, without the context itself.
     */
    static OutsideReads outsideReadsOf(Object node, Resolver resolve) {
        OutsideReads reads = new OutsideReads();
        List<Object> seen = new ArrayList<>();
        Predicate<Map<String, Object>> collect = new Predicate<Map<String, Object>>() {
            @Override
            public boolean test(Map<String, Object> each) {
                for (Object known : seen) if (known == each) return false;
                seen.add(each);
                for (String keyword : Keywords.readKeywords(each)) outsideSources(each.get(keyword), reads.sources);
                if (Keywords.isDefaultRead(each)) outsideSources(Json.get(each.get("annotations"), "default"), reads.sources);
                for (String list : new String[] {"mutations", "issues"}) {
                    if (!(each.get(list) instanceof List)) continue;
                    for (Object entry : (List<?>) each.get(list)) {
                        Map<String, Object> map = Json.map(entry);
                        if (map == null) continue;
                        outsideLeaves(map.get("conditions"), reads);
                        Map<String, Object> params = Json.map(map.get("params"));
                        if (params != null) for (Object param : params.values()) outsideSources(param, reads.sources);
                    }
                }
                for (Write write : writesOf(each, resolve)) {
                    if (write.written.part instanceof Map) someNode(write.written.part, resolve, this);
                }
                return false;
            }
        };
        someNode(node, resolve, collect);
        return reads;
    }

    /** Whether a schema has {@code issues} entries, which a view's field judges on the whole input. */
    static boolean holdsEntries(Object node, Resolver resolve) {
        return someNode(node, resolve, each -> each.get("issues") instanceof List && !((List<?>) each.get("issues")).isEmpty());
    }

    /** Whether a schema has mutations or variants at any depth, through references, so how its form data reads depends on what was read. */
    static boolean readsFormAgain(Object node, Resolver resolve) {
        return someNode(node, resolve, each -> (each.get("mutations") instanceof List && !((List<?>) each.get("mutations")).isEmpty())
            || Variants.variantsOf(each, resolve) != null);
    }

    /** Whether a schema has mutations at any depth, through references, which can change how its form data reads. */
    static boolean holdsMutations(Object node, Resolver resolve) {
        return someNode(node, resolve, each -> each.get("mutations") instanceof List && !((List<?>) each.get("mutations")).isEmpty());
    }

    /** Applies the mutations that always apply, for what describes a schema without an input. */
    static Adjust always(Resolver resolve) {
        return adjuster(resolve, (conditions, input) -> "*".equals(conditions));
    }

    /** What an adjuster gave for a node and the value at it, kept where neither the values nor the context change. */
    static final class Adjusted {
        private final Map<Identity, Map<Object, Object>> known = new ConcurrentHashMap<>();
    }

    /** A value as a key: containers by identity, which is how a view's values are the same, and text and numbers by what they are. */
    private static Object keyOf(Object value) {
        return value == null ? NULL : value instanceof Map || value instanceof List ? new Identity(value) : value;
    }

    private static final Object NULL = new Object();

    /**
     * An adjuster that asks once for each node and value. Every field of a form walks from the
     * schema's root, so without it each would match all of the root's mutations again.
     */
    static Adjust adjustOnce(Adjust adjust, Adjusted adjusted) {
        return (node, value) -> {
            if (!(node instanceof Map) || !(((Map<?, ?>) node).get("mutations") instanceof List)) return node;
            Identity key = new Identity(node);
            Map<Object, Object> byValue = adjusted.known.get(key);
            if (byValue == null) {
                Map<Object, Object> made = new ConcurrentHashMap<>();
                byValue = adjusted.known.putIfAbsent(key, made);
                if (byValue == null) byValue = made;
            }
            Object valueKey = keyOf(value);
            Object found = byValue.get(valueKey);
            if (found == null) {
                found = adjust.apply(node, value);
                byValue.put(valueKey, found);
            }
            return found;
        };
    }

    /** Whether a schema has mutations that always apply, at any depth, which the build could not apply itself. */
    static boolean alwaysChanges(Object node, Resolver resolve) {
        return someNode(node, resolve, each -> {
            if (!(each.get("mutations") instanceof List)) return false;
            for (Object mutation : (List<?>) each.get("mutations")) {
                if (mutation instanceof Map && "*".equals(((Map<?, ?>) mutation).get("conditions"))) return true;
            }
            return false;
        });
    }

    /** The path of a node's child, as {@code forEachChild} names it: a key, its items or its values, or a branch at its own. */
    private static String childPath(String at, String name, String many) {
        return name != null ? Paths.joinKey(at, name) : "[]".equals(many) ? at + "[]" : many != null ? Paths.joinPaths(at, "*") : at;
    }

    private interface ChildMap {
        /** A child mapped: a property with its key, items and an open object's values with {@code []} or {@code *}, a branch with neither. */
        Object map(Object child, String key, String many);
    }

    /** The node with each child mapped, which is the node itself when every child maps to itself. */
    private static Map<String, Object> mapChildren(Map<String, Object> node, ChildMap map) {
        Map<String, Object> copy = null;
        Map<String, Object> properties = Json.map(node.get("properties"));
        if (properties != null) {
            Map<String, Object> mapped = null;
            int index = 0;
            for (Map.Entry<String, Object> entry : properties.entrySet()) {
                Object child = map.map(entry.getValue(), entry.getKey(), null);
                if (mapped == null && child != entry.getValue()) {
                    // The first child that changes: the ones before it were as they are.
                    mapped = new LinkedHashMap<>();
                    int before = 0;
                    for (Map.Entry<String, Object> earlier : properties.entrySet()) {
                        if (before++ >= index) break;
                        mapped.put(earlier.getKey(), earlier.getValue());
                    }
                }
                if (mapped != null) mapped.put(entry.getKey(), child);
                index++;
            }
            if (mapped != null) {
                copy = new LinkedHashMap<>(node);
                copy.put("properties", mapped);
            }
        }
        if (node.get("items") instanceof Map) {
            Object items = map.map(node.get("items"), null, "[]");
            if (items != node.get("items")) {
                if (copy == null) copy = new LinkedHashMap<>(node);
                copy.put("items", items);
            }
        }
        if (node.get("additionalProperties") instanceof Map) {
            Object values = map.map(node.get("additionalProperties"), null, "*");
            if (values != node.get("additionalProperties")) {
                if (copy == null) copy = new LinkedHashMap<>(node);
                copy.put("additionalProperties", values);
            }
        }
        if (node.get("oneOf") instanceof List) {
            List<?> own = (List<?>) node.get("oneOf");
            List<Object> branches = null;
            for (int index = 0; index < own.size(); index++) {
                Object branch = map.map(own.get(index), null, null);
                if (branches == null && branch != own.get(index)) branches = new ArrayList<>(own.subList(0, index));
                if (branches != null) branches.add(branch);
            }
            if (branches != null) {
                if (copy == null) copy = new LinkedHashMap<>(node);
                copy.put("oneOf", branches);
            }
        }
        return copy != null ? copy : node;
    }

    /** Calls back for each child of a node, with what {@link #mapChildren} gives each, without copying the node. */
    private static void forEachChild(Map<String, Object> node, ChildMap each) {
        Map<String, Object> properties = Json.map(node.get("properties"));
        if (properties != null) {
            for (Map.Entry<String, Object> entry : properties.entrySet()) each.map(entry.getValue(), entry.getKey(), null);
        }
        if (node.get("items") instanceof Map) each.map(node.get("items"), null, "[]");
        if (node.get("additionalProperties") instanceof Map) each.map(node.get("additionalProperties"), null, "*");
        if (node.get("oneOf") instanceof List) for (Object branch : (List<?>) node.get("oneOf")) each.map(branch, null, null);
    }

    /** Where a node of a view keeps the schemas it came through, whose references {@link #resolveTree} put it in place of. */
    private static final String INLINED = "\u0000inlined";

    /**
     * The keys of the schemas a node references, one through another and through a nullable one's
     * branch, in a view or outside one.
     */
    static List<String> referencesOf(Object node, Resolver resolve) {
        Map<String, Object> map = Json.map(node);
        if (map == null) return List.of();
        if (map.get("oneOf") instanceof List) {
            List<Object> branches = new ArrayList<>();
            for (Object branch : (List<?>) map.get("oneOf")) {
                if (!(branch instanceof Map && ((Map<?, ?>) branch).containsKey("const") && ((Map<?, ?>) branch).get("const") == null)) {
                    branches.add(branch);
                }
            }
            return branches.size() == 1 ? referencesOf(branches.get(0), resolve) : List.of();
        }
        List<String> keys = new ArrayList<>();
        if (map.get(INLINED) instanceof List) for (Object key : (List<?>) map.get(INLINED)) keys.add((String) key);
        for (Map<String, Object> current = map; current != null && current.get("schema") instanceof String
                && !keys.contains(current.get("schema")); current = Engine.referenceOf(current, resolve)) {
            keys.add((String) current.get("schema"));
        }
        return keys;
    }

    /**
     * A node's subtree for a value, with the matching mutations applied at every node for the value
     * there, and what its keywords read in their place. References are inlined, so each use of a
     * schema, such as a billing and a shipping address, resolves for its own value. Items and the
     * values of an open object resolve for no value, since each is its own, and keep every variant to
     * choose from, as a node does outside a view. {@code read} is what its keywords read, or null for
     * a schema that reads nothing, whose nodes hold their values.
     */
    static Object resolveTree(Object node, Object value, Adjust adjust, Resolver resolve, Keywords.Reader read,
            Object around, boolean open, List<String> seen) {
        Object adjusted = adjust.apply(node, value);
        Map<String, Object> map = Json.map(adjusted);
        if (map == null) return adjusted;
        Map<String, Object> current = read != null && (!Keywords.readKeywords(map).isEmpty() || Keywords.isDefaultRead(map))
            ? Keywords.describeKeywords(map, read, around) : map;
        String key = Json.string(current.get("schema"));
        Map<String, Object> variant = open || key != null ? null : Variants.variantFor(current, value, resolve);
        if (variant != null) return resolveTree(variant, value, adjust, resolve, read, around, open, seen);
        if (key == null) {
            // What the value's own keys bring is required of it as any key is.
            if (current.get("dependentRequired") instanceof Map) {
                current = Json.merge(current);
                current.put("required", new ArrayList<>(Engine.requiredKeys(current, value).keySet()));
            }
            Object here = value;
            Map<String, Object> self = current;
            return mapChildren(self, (child, name, many) -> resolveTree(child,
                many != null ? null : name != null ? Json.get(here, name) : here, adjust, resolve, read,
                // A field's and an open value's is this object. An item's is the one around its list.
                name != null || "*".equals(many) ? here : around, open || many != null, seen));
        }
        Map<String, Object> target = seen.contains(key) ? null : Engine.referenceOf(current, resolve);
        if (target == null) return current;
        List<String> inside = new ArrayList<>(seen);
        inside.add(key);
        Map<String, Object> inner = Json.map(resolveTree(target, value, adjust, resolve, read, around, open, inside));
        // The reference's own annotations win over the referenced schema's, as they do outside a view.
        Map<String, Object> found = new LinkedHashMap<>(inner);
        found.put("annotations", Json.merge(inner.get("annotations"), current.get("annotations")));
        List<Object> through = new ArrayList<>();
        through.add(key);
        if (inner.get(INLINED) instanceof List) through.addAll((List<?>) inner.get(INLINED));
        found.put(INLINED, through);
        return found;
    }

    /** Whether a value a mutation writes holds a keyword that reads, at any depth. */
    private static boolean writesReads(Object value) {
        if (value instanceof List) {
            for (Object item : (List<?>) value) if (writesReads(item)) return true;
            return false;
        }
        Map<String, Object> map = Json.map(value);
        if (map == null) return false;
        if (!Keywords.readKeywords(map).isEmpty() || Keywords.isDefaultRead(map)) return true;
        for (Object child : map.values()) if (writesReads(child)) return true;
        return false;
    }

    /** Whether a mutation's operation can leave a keyword that reads: one it writes, or one in a node it writes. */
    private static boolean operationReads(Object each) {
        Map<String, Object> operation = Json.map(each);
        if (operation == null) return false;
        List<?> path = Json.list(operation.get("path"));
        Object last = path == null || path.isEmpty() ? null : path.get(path.size() - 1);
        Object value = operation.get("value");
        return writesReads(value)
            || (value instanceof Map && (Keywords.READ_KEYWORDS.contains(last) || "default".equals(last)))
            || ("annotations".equals(last) && Keywords.isDefaultRead(Json.merge(Map.of("annotations", value == null ? Map.of() : value))));
    }

    /** Whether a test holds for a node or any under it, at any depth and through references. */
    static boolean someNode(Object node, Resolver resolve, Predicate<Map<String, Object>> test) {
        return someNode(node, resolve, test, new ArrayList<>());
    }

    private static boolean someNode(Object value, Resolver resolve, Predicate<Map<String, Object>> test, List<String> seen) {
        Map<String, Object> node = Json.map(value);
        if (node == null) return false;
        if (test.test(node)) return true;
        String key = Json.string(node.get("schema"));
        if (key != null && !seen.contains(key)) {
            seen.add(key);
            if (someNode(Engine.referenceOf(node, resolve), resolve, test, seen)) return true;
        }
        boolean[] found = {false};
        forEachChild(node, (child, name, many) -> {
            found[0] = found[0] || someNode(child, resolve, test, seen);
            return child;
        });
        return found[0];
    }

    /** Whether a node's own keywords or {@code default} are read, or can be once one of its mutations matches. */
    private static boolean holdsReads(Map<String, Object> node) {
        if (!Keywords.readKeywords(node).isEmpty() || Keywords.isDefaultRead(node)) return true;
        if (!(node.get("mutations") instanceof List)) return false;
        for (Object mutation : (List<?>) node.get("mutations")) {
            if (!(Json.get(mutation, "operations") instanceof List)) continue;
            for (Object operation : (List<?>) Json.get(mutation, "operations")) if (operationReads(operation)) return true;
        }
        return false;
    }

    /**
     * Whether any keyword of a node, at any depth and through references, or any {@code default}
     * beside them, is read rather than written, or can be once a mutation matches, so what describes
     * the node depends on the context.
     */
    static boolean readsValues(Object node, Resolver resolve) {
        return someNode(node, resolve, Views::holdsReads);
    }

    /**
     * Whether a node's answers follow the context, at any depth and through references: through what
     * its keywords read, or through a condition of its mutations or issues that reads more than the
     * value validated.
     */
    static boolean followsContext(Object node, Resolver resolve) {
        return someNode(node, resolve, each -> {
            if (holdsReads(each)) return true;
            for (String list : List.of("mutations", "issues")) {
                if (!(each.get(list) instanceof List)) continue;
                for (Object entry : (List<?>) each.get(list)) {
                    if (entry instanceof Map && Engine.readsOutside(((Map<?, ?>) entry).get("conditions"))) return true;
                }
            }
            return false;
        });
    }

    /** The most rows past the end of a list that a value is placed at. */
    private static final int MAX_PLACED_GAP = 1024;

    /** Whether a value can be placed at a path, which it cannot when a row is further past the end of its list than a form has gaps. */
    static boolean canPlace(Object values, List<Paths.Step> steps) {
        if (steps.size() > Paths.MAX_PATH_STEPS) return false;
        Object at = values;
        for (Paths.Step step : steps) {
            if (step.kind == Paths.Kind.INDEX) {
                int size = at instanceof List ? ((List<?>) at).size() : 0;
                if (step.index > size + MAX_PLACED_GAP) return false;
                at = at instanceof List && step.index < size ? ((List<?>) at).get(step.index) : null;
            } else if (step.kind == Paths.Kind.KEY) {
                at = Json.get(at, step.key);
            } else {
                return true;
            }
        }
        return true;
    }

    /**
     * Values with a value at a path, so the fields around it read as they will: the values themselves
     * where they hold it already, as they do for every field of a form but the one that changes, or a
     * copy. {@code []} and {@code *} name no one place.
     */
    static Object place(Object values, List<Paths.Step> steps, Object value) {
        if (steps.isEmpty()) return value;
        Paths.Step step = steps.get(0);
        List<Paths.Step> rest = steps.subList(1, steps.size());
        if (step.kind == Paths.Kind.KEY) {
            Object held = Json.get(values, step.key);
            Object placed = place(held, rest, value);
            boolean missing = placed == ConditionReader.ABSENT;
            if (same(held, placed) && values instanceof Map && ((Map<?, ?>) values).containsKey(step.key) != missing) return values;
            Map<String, Object> copy = Json.merge(values);
            // A field with no value is not there, as it is not in a form's state, and the marker is no value to hold.
            if (missing) copy.remove(step.key);
            else copy.put(step.key, placed);
            return copy;
        }
        if (step.kind == Paths.Kind.INDEX) {
            List<?> list = values instanceof List ? (List<?>) values : List.of();
            Object held = step.index < list.size() ? list.get(step.index) : null;
            Object placed = place(held, rest, value);
            if (step.index < list.size() && same(held, placed)) return values;
            List<Object> copy = new ArrayList<>(list);
            while (copy.size() <= step.index) copy.add(null);
            copy.set(step.index, placed == ConditionReader.ABSENT ? null : placed);
            return copy;
        }
        return values;
    }

    /** Whether two values are one: the same object, or equal text, numbers of one kind or booleans. */
    private static boolean same(Object held, Object value) {
        return held == value || ((held instanceof String || held instanceof Number || held instanceof Boolean) && held.equals(value));
    }

    /** A path relative to a node, which may be the node's own or start at its items, joined to the node's. */
    private static String placed(String at, String path) {
        return Paths.joinPaths(at, path);
    }

    /**
     * The fields, relative to a node, that its rules read beside the one they judge: those the
     * conditions of its mutations and issues name, those that bring others through
     * {@code dependentRequired}, and those a keyword looks up its value by, at any depth and through
     * references, as {@code field} takes paths: {@code accountType}, {@code address.country} or
     * {@code items[].room}.
     */
    static List<String> readsOf(Object node, Resolver resolve) {
        List<String> reads = new ArrayList<>();
        readsIn(node, "", new ArrayList<>(), null, resolve, reads);
        return reads;
    }

    private static void readsIn(Object value, String at, List<String> seen, String owner, Resolver resolve, List<String> reads) {
        Map<String, Object> current = Json.map(value);
        if (current == null) return;
        Joiner join = path -> Paths.joinDots(at, path);
        // A lookup's key is a field beside this one, which nothing names from the field itself.
        if (owner != null) {
            for (String keyword : Keywords.readKeywords(current)) {
                Keywords.inputsOfSource(current.get(keyword), path -> {
                    String read = Paths.joinDots(owner, path);
                    if (!reads.contains(read)) reads.add(read);
                });
            }
        }
        for (String list : List.of("mutations", "issues")) {
            if (!(current.get(list) instanceof List)) continue;
            for (Object entry : (List<?>) current.get(list)) {
                Engine.inputsOf(entry instanceof Map ? ((Map<?, ?>) entry).get("conditions") : null, path -> {
                    if (!reads.contains(join.of(path))) reads.add(join.of(path));
                });
            }
        }
        // What a mutation writes reads once it matches, as what the node holds does.
        for (Write write : writesOf(current, resolve)) {
            readsIn(write.written.part, placed(at, write.written.at), seen, ownerOf(at, write.written, owner), resolve, reads);
        }
        // What tells variants apart is read, to know which fields there are.
        Variants.Found variants = Variants.variantsOf(current, resolve);
        if (variants != null && !reads.contains(Paths.joinKey(at, variants.key))) reads.add(Paths.joinKey(at, variants.key));
        // A key that brings others is read, to know whether they are required.
        if (current.get("dependentRequired") instanceof Map) {
            for (Object trigger : ((Map<?, ?>) current.get("dependentRequired")).keySet()) {
                if (!reads.contains(Paths.joinKey(at, (String) trigger))) reads.add(Paths.joinKey(at, (String) trigger));
            }
        }
        String key = Json.string(current.get("schema"));
        if (key != null && !seen.contains(key)) {
            List<String> inside = new ArrayList<>(seen);
            inside.add(key);
            readsIn(Engine.referenceOf(current, resolve), at, inside, owner, resolve, reads);
        }
        forEachChild(current, (child, name, many) -> {
            String path = childPath(at, name, many);
            readsIn(child, path, seen, name != null || "*".equals(many) ? at : owner, resolve, reads);
            return child;
        });
    }

    @FunctionalInterface
    private interface Joiner {
        String of(String path);
    }

    /** What an operation writes into a field of a node, and where it sits there. */
    static final class Written {
        /** The field it writes into, relative to the mutation's node, or an empty path for that node. */
        final String at;
        /** The object that field sits in, when it is not the mutation's node itself. */
        final String owner;
        /** What the field's node holds where nothing matches. */
        final Object before;
        /** The path left inside the field's node: empty when the whole node is written. */
        final List<Object> rest;
        /** The field's node as the operation writes it, with nothing but what it writes. */
        final Object part;
        /** The schemas its path goes past, each with the field that references it. */
        final List<Object[]> past;

        Written(String at, String owner, Object before, List<Object> rest, Object part, List<Object[]> past) {
            this.at = at;
            this.owner = owner;
            this.before = before;
            this.rest = rest;
            this.part = part;
            this.past = past;
        }
    }

    /** One operation of a node's mutations, with its mutation and what it writes. */
    static final class Write {
        final Map<String, Object> mutation;
        final Map<String, Object> operation;
        final Written written;

        Write(Map<String, Object> mutation, Map<String, Object> operation, Written written) {
            this.mutation = mutation;
            this.operation = operation;
            this.written = written;
        }
    }

    /** Follows an operation's path through {@code properties}, {@code items} and references to the field it writes into. */
    private static Written writtenBy(Map<String, Object> operation, Map<String, Object> node, Resolver resolve) {
        List<?> path = (List<?>) operation.get("path");
        String at = "";
        String owner = null;
        Object before = node;
        int index = 0;
        List<Object[]> past = new ArrayList<>();
        while (index < path.size()) {
            Object next = index + 1 < path.size() ? path.get(index + 1) : null;
            List<Object> passed = new ArrayList<>();
            for (Object each = before; each instanceof Map && ((Map<?, ?>) each).get("schema") instanceof String; ) {
                each = Engine.referenceOf(Json.map(each), resolve);
                if (!(each instanceof Map) || containsIdentity(passed, each)) break;
                passed.add(each);
                past.add(new Object[] {at, each});
            }
            before = Engine.followNode(before, resolve);
            Object part = path.get(index);
            if ("properties".equals(part) && next instanceof String) {
                owner = at;
                at = Paths.joinKey(at, (String) next);
                before = Json.get(Json.get(before, "properties"), (String) next);
                index += 2;
            } else if ("items".equals(part)) {
                at = at + "[]";
                before = Json.get(before, "items");
                index += 1;
            } else if ("oneOf".equals(part) && next instanceof Number) {
                // A branch's fields sit where the node's do.
                Object branches = Json.get(before, "oneOf");
                int branch = ((Number) next).intValue();
                before = branches instanceof List && branch >= 0 && branch < ((List<?>) branches).size()
                    ? ((List<?>) branches).get(branch) : null;
                index += 2;
            } else break;
        }
        List<Object> rest = new ArrayList<>(path.subList(index, path.size()));
        Object part = operation.get("value");
        for (int step = rest.size() - 1; step >= 0; step--) {
            Object key = rest.get(step);
            Object inside = part;
            if (key instanceof String) {
                Map<String, Object> wrapped = new LinkedHashMap<>();
                wrapped.put((String) key, inside);
                part = wrapped;
            } else part = new ArrayList<>(Arrays.asList(inside));
        }
        return new Written(at, owner, before, rest, part, past);
    }

    private static boolean containsIdentity(List<Object> list, Object item) {
        for (Object each : list) if (each == item) return true;
        return false;
    }

    /** Every operation of a node's mutations, with its mutation and what it writes. */
    static List<Write> writesOf(Map<String, Object> node, Resolver resolve) {
        List<Write> writes = new ArrayList<>();
        if (!(node.get("mutations") instanceof List)) return writes;
        for (Object each : (List<?>) node.get("mutations")) {
            Map<String, Object> mutation = Json.map(each);
            if (mutation == null || !(mutation.get("operations") instanceof List)) continue;
            for (Object item : (List<?>) mutation.get("operations")) {
                Map<String, Object> operation = Json.map(item);
                if (operation != null && operation.get("path") instanceof List) {
                    writes.add(new Write(mutation, operation, writtenBy(operation, node, resolve)));
                }
            }
        }
        return writes;
    }

    /** The object around the field an operation writes into, whose fields a lookup there reads. */
    private static String ownerOf(String at, Written written, String owner) {
        return written.owner == null ? owner : placed(at, written.owner);
    }

    /** The names a value lists, a string, strings, or the lists of a map, for a change to what is required. */
    private static void namesIn(Object value, List<String> into) {
        if (value instanceof String) {
            if (!into.contains(value)) into.add((String) value);
        } else if (value instanceof List) {
            for (Object item : (List<?>) value) namesIn(item, into);
        } else if (value instanceof Map) {
            for (Object item : ((Map<?, ?>) value).values()) namesIn(item, into);
        }
    }

    /** The keywords that list an object's fields, so a change to one changes those fields rather than the object. */
    private static final List<String> LISTS_FIELDS = Arrays.asList("required", "dependentRequired");

    /**
     * The fields, relative to a node, that one of its mutation's operations changes: the field it
     * writes into, or for a change to what that object requires, every field it names. One that sets
     * or removes a whole list changes every field the list can hold too, whether the node, another
     * mutation or a schema it reaches into put it there. A change to {@code messages} changes no rule.
     */
    private static List<String> changedFields(Map<String, Object> operation, Written written,
            java.util.function.BiFunction<String, String, List<Object>> listed, Resolver resolve) {
        Object keyword = written.rest.isEmpty() ? null : written.rest.get(0);
        if (keyword instanceof String && LISTS_FIELDS.contains(keyword)) {
            List<String> names = new ArrayList<>();
            namesIn(operation.get("value"), names);
            Object op = operation.get("op");
            if ("set".equals(op) || "remove".equals(op)) {
                namesIn(Json.get(written.before, (String) keyword), names);
                for (Object other : listed.apply(written.at, (String) keyword)) namesIn(other, names);
                // A change to one use of a schema comes after the schema's own, so it undoes those too.
                for (Object[] past : written.past) {
                    for (Write write : writesOf(Json.map(past[1]), resolve)) {
                        if (placed((String) past[0], write.written.at).equals(written.at) && !write.written.rest.isEmpty()
                                && keyword.equals(write.written.rest.get(0))) {
                            namesIn(write.operation.get("value"), names);
                        }
                    }
                }
            }
            List<String> fields = new ArrayList<>();
            for (String name : names) fields.add(Paths.joinKey(written.at, name));
            return fields;
        }
        return written.at.isEmpty() ? List.of() : List.of(written.at);
    }

    private static final class Entry {
        final List<String> reads;
        final String target;

        Entry(List<String> reads, String target) {
            this.reads = reads;
            this.target = target;
        }
    }

    private static final class Hide {
        final String by;
        final String field;

        Hide(String by, String field) {
            this.by = by;
            this.field = field;
        }
    }

    /**
     * Which fields, relative to a node, to validate again when another changes: for each field the
     * conditions of a mutation or an issue entry read, at any depth and through references, the fields
     * that mutation changes and the field that entry reports at, whether its conditions match now or
     * not, as {@link #readsOf} writes paths. An entry's {@code params} read too, since its message
     * words what they read. An entry also waits while a field it reads is malformed, so what can
     * change that field's rules changes the entry's answer, and any rule reads an excluded field as
     * absent.
     */
    static Map<String, Set<String>> dependentsOf(Object node, Resolver resolve) {
        Map<String, Set<String>> index = new LinkedHashMap<>();
        List<Entry> entries = new ArrayList<>();
        // The fields whose exclusion a field decides, by that field.
        List<Hide> hides = new ArrayList<>();
        // The places whose `required` a mutation writes, and those it writes whole, which can change
        // what an object always requires.
        List<String> rewritten = new ArrayList<>();
        BiConsumer<String, String> add = (read, target) -> {
            if (target.isEmpty() || target.equals(read)) return;
            index.computeIfAbsent(read, key -> new LinkedHashSet<>()).add(target);
        };
        dependentsIn(node, "", new ArrayList<>(), null, resolve, index, add, entries, hides, rewritten);
        // An optional object left with no values once read is not there, so each field inside one decides
        // whether its own fields are asked for, at every depth.
        optionals(node, "", new ArrayList<>(), resolve, add, rewritten);
        // Entries judge no shape themselves, so one pass over what the rest can change is enough.
        List<Map.Entry<String, Set<String>>> shaped = new ArrayList<>(index.entrySet());
        for (Entry entry : entries) {
            for (String read : entry.reads) add.accept(read, entry.target);
            Set<String> reads = new HashSet<>(entry.reads);
            for (Map.Entry<String, Set<String>> changed : shaped) {
                for (String field : changed.getValue()) {
                    if (reads.contains(field)) {
                        add.accept(changed.getKey(), entry.target);
                        break;
                    }
                }
            }
        }
        // Rules read an excluded field as absent, so what decides that decides what they answer too,
        // through as many fields as exclude one another in turn.
        for (int before = -1; !hides.isEmpty() && before != size(index); ) {
            before = size(index);
            for (Hide hide : hides) {
                for (Map.Entry<String, Set<String>> entry : new ArrayList<>(index.entrySet())) {
                    String read = entry.getKey();
                    if (read.equals(hide.field) || read.startsWith(hide.field + ".") || read.startsWith(hide.field + "[]")) {
                        for (String target : new ArrayList<>(entry.getValue())) add.accept(hide.by, target);
                    }
                }
            }
        }
        return index;
    }

    /** Whether a field holds an object, as a dependent sees it: its own or a referenced one, with properties or branches. */
    private static boolean holdsObjectField(Object field, Resolver resolve) {
        Map<String, Object> target = Json.map(field);
        if (target != null && target.get("schema") instanceof String) target = Engine.referenceOf(target, resolve);
        return target != null && ("object".equals(target.get("type")) || target.get("properties") instanceof Map || target.get("oneOf") instanceof List);
    }

    /** The names of the fields an object's node has, through references and branches. */
    private static void ownFields(Object current, List<String> seen, Set<String> found, Resolver resolve) {
        Map<String, Object> node = Json.map(current);
        if (node == null) return;
        if (node.get("schema") instanceof String) {
            String key = (String) node.get("schema");
            if (!seen.contains(key)) {
                List<String> inside = new ArrayList<>(seen);
                inside.add(key);
                ownFields(Engine.referenceOf(node, resolve), inside, found, resolve);
            }
            return;
        }
        if (node.get("properties") instanceof Map) {
            for (Object name : ((Map<?, ?>) node.get("properties")).keySet()) found.add((String) name);
        }
        if (node.get("oneOf") instanceof List) for (Object branch : (List<?>) node.get("oneOf")) ownFields(branch, seen, found, resolve);
    }

    /** The paths of every field and item inside a node, through references. */
    private static void inside(Object current, String at, List<String> seen, Resolver resolve, Set<String> found) {
        Map<String, Object> node = Json.map(current);
        if (node == null) return;
        if (node.get("schema") instanceof String) {
            String key = (String) node.get("schema");
            if (!seen.contains(key)) {
                List<String> deeper = new ArrayList<>(seen);
                deeper.add(key);
                inside(Engine.referenceOf(node, resolve), at, deeper, resolve, found);
            }
            return;
        }
        forEachChild(node, (child, name, many) -> {
            String path = childPath(at, name, many);
            if (name != null || many != null) found.add(path);
            inside(child, path, seen, resolve, found);
            return child;
        });
    }

    private static void optionals(Object current, String at, List<String> seen, Resolver resolve, BiConsumer<String, String> add,
            List<String> rewritten) {
        Map<String, Object> node = Json.map(current);
        if (node == null) return;
        if (node.get("schema") instanceof String) {
            String key = (String) node.get("schema");
            if (!seen.contains(key)) {
                List<String> deeper = new ArrayList<>(seen);
                deeper.add(key);
                optionals(Engine.referenceOf(node, resolve), at, deeper, resolve, add, rewritten);
            }
            return;
        }
        forEachChild(node, (child, name, many) -> {
            String path = childPath(at, name, many);
            // An object the parent always requires is there whatever its fields hold, so they decide
            // nothing about it, unless a mutation can change what the parent requires.
            boolean always = node.get("required") instanceof List && ((List<?>) node.get("required")).contains(name)
                && !rewritten.contains(at) && !Derived.takesNull(child, resolve, new Seen());
            if (name != null && !always && holdsObjectField(child, resolve)) {
                Set<String> own = new LinkedHashSet<>();
                ownFields(child, seen, own, resolve);
                Set<String> found = new LinkedHashSet<>();
                inside(child, path, seen, resolve, found);
                for (String read : found) for (String field : own) add.accept(read, Paths.joinKey(path, field));
            }
            optionals(child, path, seen, resolve, add, rewritten);
            return child;
        });
    }

    private static int size(Map<String, Set<String>> index) {
        int total = 0;
        for (Set<String> list : index.values()) total += list.size();
        return total;
    }

    private static void dependentsIn(Object value, String at, List<String> seen, String owner, Resolver resolve,
            Map<String, Set<String>> index, BiConsumer<String, String> add, List<Entry> entries, List<Hide> hides,
            List<String> rewritten) {
        Map<String, Object> current = Json.map(value);
        if (current == null) return;
        Joiner join = path -> Paths.joinDots(at, path);
        if (owner != null) {
            for (String keyword : Keywords.readKeywords(current)) {
                Keywords.inputsOfSource(current.get(keyword), path -> add.accept(Paths.joinDots(owner, path), at));
            }
        }
        List<Write> writes = writesOf(current, resolve);
        java.util.function.BiFunction<String, String, List<Object>> listed = (field, keyword) -> {
            List<Object> values = new ArrayList<>();
            for (Write write : writes) {
                if (write.written.at.equals(field) && !write.written.rest.isEmpty() && keyword.equals(write.written.rest.get(0))) {
                    values.add(write.operation.get("value"));
                }
            }
            return values;
        };
        for (Write write : writes) {
            List<String> fields = changedFields(write.operation, write.written, listed, resolve);
            // A field written whole is excluded, or not, as what is written says.
            boolean excludes = write.written.rest.isEmpty() || Json.get(write.written.part, "excluded") != null;
            if (write.written.rest.isEmpty() || "required".equals(write.written.rest.get(0))) rewritten.add(placed(at, write.written.at));
            Engine.inputsOf(write.mutation.get("conditions"), path -> {
                for (String field : fields) {
                    add.accept(join.of(path), placed(at, field));
                    if (excludes) hides.add(new Hide(join.of(path), placed(at, field)));
                }
            });
            // What it writes reads once the mutation matches, as what the node holds does.
            dependentsIn(write.written.part, placed(at, write.written.at), seen, ownerOf(at, write.written, owner), resolve,
                index, add, entries, hides, rewritten);
        }
        if (current.get("issues") instanceof List) {
            for (Object each : (List<?>) current.get("issues")) {
                Map<String, Object> entry = Json.map(each);
                if (entry == null) continue;
                String target = entry.get("path") instanceof String ? join.of((String) entry.get("path")) : at;
                List<String> reads = new ArrayList<>();
                Engine.inputsOf(entry.get("conditions"), path -> reads.add(join.of(path)));
                Map<String, Object> params = Json.map(entry.get("params"));
                if (params != null) {
                    for (Object param : params.values()) Keywords.inputsOfSource(param, path -> reads.add(join.of(path)));
                }
                entries.add(new Entry(reads, target));
            }
        }
        // Choosing another variant takes away the fields of the one before.
        Variants.Found variants = Variants.variantsOf(current, resolve);
        if (variants != null) {
            String by = Paths.joinKey(at, variants.key);
            for (Variants.Branch branch : variants.branches) {
                for (String name : Json.map(branch.node.get("properties")).keySet()) {
                    add.accept(by, Paths.joinKey(at, name));
                    if (!name.equals(variants.key)) hides.add(new Hide(by, Paths.joinKey(at, name)));
                }
            }
        }
        if (current.get("dependentRequired") instanceof Map) {
            for (Map.Entry<?, ?> trigger : ((Map<?, ?>) current.get("dependentRequired")).entrySet()) {
                List<String> names = new ArrayList<>();
                namesIn(trigger.getValue(), names);
                for (String name : names) add.accept(Paths.joinKey(at, (String) trigger.getKey()), Paths.joinKey(at, name));
            }
        }
        String key = Json.string(current.get("schema"));
        if (key != null && !seen.contains(key)) {
            List<String> inside = new ArrayList<>(seen);
            inside.add(key);
            dependentsIn(Engine.referenceOf(current, resolve), at, inside, owner, resolve, index, add, entries, hides, rewritten);
        }
        forEachChild(current, (child, name, many) -> {
            String path = childPath(at, name, many);
            dependentsIn(child, path, seen, name != null || "*".equals(many) ? at : owner, resolve, index, add, entries, hides, rewritten);
            return child;
        });
    }

    /** A path as {@link #readsOf} writes it, with {@code []} for every index, and the indexes it held in order. */
    static final class Canonical {
        final String path;
        final List<Integer> indexes;

        Canonical(String path, List<Integer> indexes) {
            this.path = path;
            this.indexes = indexes;
        }
    }

    static Canonical canonicalRead(List<Paths.Step> steps) {
        String path = "";
        List<Integer> indexes = new ArrayList<>();
        for (Paths.Step step : steps) {
            if (step.kind == Paths.Kind.KEY) path = Paths.joinKey(path, step.key);
            else if (step.kind == Paths.Kind.VALUES) path = Paths.joinPaths(path, "*");
            else {
                path = path + "[]";
                if (step.kind == Paths.Kind.INDEX) indexes.add(step.index);
            }
        }
        return new Canonical(path, indexes);
    }

    /**
     * A dependent's path for a form library, with the indexes of the field that changed where the two
     * share a list, so a row's dependents are that row's: {@code items[].price} for
     * {@code items.2.room} is {@code items.2.price}. A list they do not share keeps {@code []}.
     */
    static String placeIndexes(String dependent, String changed, List<Integer> indexes) {
        List<Paths.Step> steps = Paths.parse(dependent);
        List<Paths.Step> changedSteps = Paths.parse(changed);
        List<Paths.Step> placed = new ArrayList<>();
        int list = 0;
        boolean unshared = false;
        for (int at = 0; at < steps.size(); at++) {
            Paths.Step step = steps.get(at);
            if (step.kind != Paths.Kind.ITEMS || unshared) {
                placed.add(step);
                continue;
            }
            // The same list in both, reached by the same fields, and an index the change names.
            boolean shared = list < indexes.size();
            for (int index = 0; shared && index <= at; index++) shared = sameStep(steps.get(index), index < changedSteps.size() ? changedSteps.get(index) : null);
            if (!shared) {
                unshared = true;
                placed.add(step);
                continue;
            }
            placed.add(Paths.Step.index(indexes.get(list++)));
        }
        return Paths.formatSteps(placed);
    }

    private static boolean sameStep(Paths.Step step, Paths.Step other) {
        return other != null && step.kind == other.kind && (step.kind != Paths.Kind.KEY || step.key.equals(other.key));
    }

    /**
     * The fields required now in a value, by dots with each row's index, with each node's matching
     * mutations applied for the value at it, inside the objects and rows the value holds, and those of
     * them without a value. A field with no key is absent, as validation reads it.
     */
    static SchemaProgress progressOf(Object node, Object value, Adjust adjust, Resolver resolve, Keywords.Reader read) {
        List<String> required = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        progressIn(node, "", value, new ArrayList<>(), adjust, resolve, read, required, missing);
        return new SchemaProgress(required, missing);
    }

    private static final Object NOT_GIVEN = new Object();

    /** Whether a value is one of a field's choices now, or the field has none. A list of choices is, while one of its items still is. */
    private static boolean isChoice(Object field, Object value, Resolver resolve) {
        List<SchemaOption> options = Derived.options(field, resolve);
        if (options.isEmpty()) return true;
        if (value instanceof List) {
            for (Object item : (List<?>) value) if (offered(options, item)) return true;
            return false;
        }
        return offered(options, value);
    }

    private static boolean offered(List<SchemaOption> options, Object item) {
        for (SchemaOption option : options) if (Json.same(option.getValue(), item)) return true;
        return false;
    }

    private static void progressIn(Object current, String at, Object value, List<String> seen, Adjust adjust, Resolver resolve, Keywords.Reader read,
            List<String> required, List<String> missing) {
        Object resolved = adjust.apply(current, value);
        List<String> followed = new ArrayList<>(seen);
        while (resolved instanceof Map && ((Map<?, ?>) resolved).get("schema") instanceof String) {
            String key = (String) ((Map<?, ?>) resolved).get("schema");
            if (followed.contains(key)) return;
            followed.add(key);
            resolved = adjust.apply(Engine.referenceOf(Json.map(resolved), resolve), value);
        }
        Map<String, Object> node = Json.map(resolved);
        // The variant the value says it is, or the branch that takes it, such as a nullable object's.
        if (node != null) {
            Object branch = Variants.variantFor(node, value, resolve);
            if (branch == null && node.get("oneOf") instanceof List) branch = Engine.soleBranch(node, value, resolve);
            if (branch != null) {
                progressIn(branch, at, value, followed, adjust, resolve, read, required, missing);
                return;
            }
        }
        if (node == null) return;
        if (value instanceof List) {
            if (!node.containsKey("items")) return;
            List<?> list = (List<?>) value;
            for (int index = 0; index < list.size(); index++) {
                progressIn(node.get("items"), Paths.joinPaths(at, String.valueOf(index)), list.get(index), followed, adjust, resolve, read,
                    required, missing);
            }
            return;
        }
        if (!(value instanceof Map)) return;
        Map<String, Object> properties = Json.map(node.get("properties"));
        Map<String, String> keys = Engine.requiredKeys(node, value);
        for (String name : keys.keySet()) {
            Object field = properties == null ? null : properties.get(name);
            // An object is no field to fill: its own required fields are, below.
            if (Boolean.TRUE.equals(Json.get(field, "excluded")) || Reading.holdsObject(field, resolve)) continue;
            String path = Paths.joinKey(at, name);
            Object given = ((Map<?, ?>) value).containsKey(name) ? ((Map<?, ?>) value).get(name) : NOT_GIVEN;
            required.add(path);
            // A list with nothing in it is missing, and so is a value that is no longer one of the field's choices.
            // The choices it has now, such as those a lookup by another field gives.
            Object choices = read != null && field instanceof Map && !Keywords.readKeywords(Json.map(field)).isEmpty()
                ? Keywords.describeKeywords(Json.map(field), read, value) : field;
            if (given == NOT_GIVEN || (given instanceof List && ((List<?>) given).isEmpty()) || !isChoice(choices, given, resolve)) missing.add(path);
        }
        if (properties != null) {
            // In name order, which every SDK can follow whatever its maps keep.
            List<String> names = new ArrayList<>(properties.keySet());
            names.sort(Derived::compareNames);
            for (String name : names) {
                Object field = properties.get(name);
                if (((Map<?, ?>) value).containsKey(name)) {
                    progressIn(field, Paths.joinKey(at, name), ((Map<?, ?>) value).get(name), followed, adjust, resolve, read, required, missing);
                } else if (keys.containsKey(name) && !Boolean.TRUE.equals(Json.get(field, "excluded")) && Reading.holdsObject(field, resolve)) {
                    // A required object nothing was entered for counts what it asks for.
                    progressIn(field, Paths.joinKey(at, name), new LinkedHashMap<String, Object>(), followed, adjust, resolve, read, required, missing);
                }
            }
        }
    }
}

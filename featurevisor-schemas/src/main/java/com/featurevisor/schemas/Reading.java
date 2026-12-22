package com.featurevisor.schemas;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.featurevisor.sdk.ConditionReader;

/**
 * Reads a value as a schema's rules see it, which is also what a form sends:
 *
 * <ul>
 * <li>a field that is {@code excluded} is not there,
 * <li>a field whose node says {@code blank: absent} is not there when it holds null, NaN, or text that
 * is empty or all white space,
 * <li>text whose node says {@code trim: true} has no white space around it,
 * <li>a field of a variant that the value does not say it is is not there.
 * </ul>
 *
 * Only a field can be absent, so the value itself and a list's items never are. What nothing changes
 * is shared with the value given, which is never changed. Under a {@code oneOf}, a value is read as
 * the one branch that takes its kind says, and is left as given where several take it, until judging
 * it says which one did, for {@link #settled}.
 *
 * <p>A node's mutations match the value as it is read, and can change how it is read, so the two are
 * settled together: each round reads the value given under the mutations that matched the round
 * before, until the same ones match. Lint refuses a field whose exclusion depends on itself, which is
 * all that could keep them from settling, and one round per mutation is then enough.
 *
 * <p>One reading serves one validation or one view, on one thread at a time.
 */
final class Reading {
    private final Views.Adjust adjust;
    private final Resolver resolve;
    /** A value that nests through references is read once for each schema it meets, however many rounds the nodes around it take. */
    private Map<Object, Map<Object, Object>> known;
    /** By the {@code oneOf} and the value, the branch that took it and how that branch read it. */
    private Map<Object, Map<Object, Taken>> taken;
    private boolean differs;
    private boolean settling;

    private static final class Taken {
        final Object branch;
        final Object read;

        Taken(Object branch, Object read) {
            this.branch = branch;
            this.read = read;
        }
    }

    /** Whether excluded fields, and those of variants the value is not, stay, so what is left out is only what holds no value, as a saved record is judged. */
    private final boolean keepExcluded;

    Reading(Views.Adjust adjust, Resolver resolve) {
        this(adjust, resolve, false);
    }

    Reading(Views.Adjust adjust, Resolver resolve, boolean keepExcluded) {
        this.adjust = adjust;
        this.resolve = resolve;
        this.keepExcluded = keepExcluded;
    }

    /** Whether a value says nothing was entered: null, NaN, or text that is empty or all white space. */
    private static boolean isBlank(Object value) {
        if (value == null) return true;
        if (value instanceof String) return trim((String) value).isEmpty();
        return value instanceof Number && Double.isNaN(((Number) value).doubleValue());
    }

    /** Whether a character is white space as JavaScript's {@code trim} and {@code \s} read it. */
    static boolean isSpace(char character) {
        return (character >= 0x09 && character <= 0x0D) || character == ' ' || character == 0xA0 || character == 0x1680
            || (character >= 0x2000 && character <= 0x200A) || character == 0x2028 || character == 0x2029
            || character == 0x202F || character == 0x205F || character == 0x3000 || character == 0xFEFF;
    }

    /** Text without the white space around it, as JavaScript reads it, which Java's own {@code trim} and {@code strip} do not. */
    static String trim(String text) {
        int start = 0;
        int end = text.length();
        while (start < end && isSpace(text.charAt(start))) start++;
        while (end > start && isSpace(text.charAt(end - 1))) end--;
        return start == 0 && end == text.length() ? text : text.substring(start, end);
    }

    /** Whether a node is left out of its object, whatever its value is. */
    private static boolean isExcluded(Object node) {
        return node instanceof Map && Boolean.TRUE.equals(((Map<?, ?>) node).get("excluded"));
    }

    /** Whether a field holds an object: its own, a schema's it references, or a nullable one's. */
    static boolean holdsObject(Object field, Resolver resolve) {
        Map<String, Object> node = Engine.resolveNode(field, resolve);
        if (node == null) return false;
        return Derived.isObjectNode(node) || Derived.isObjectNode(Derived.nonNullBranch(node, resolve));
    }

    /** Whether a node has a field that holds an object, which is absent when it is left with no values. */
    private static boolean hasObjectField(Map<String, Object> node, Resolver resolve) {
        Map<String, Object> properties = Json.map(node.get("properties"));
        if (properties == null) return false;
        for (Object field : properties.values()) if (holdsObject(field, resolve)) return true;
        return false;
    }

    /** Whether a node's own keywords change how a value is read. */
    private static boolean readsDifferently(Map<String, Object> node) {
        return node.get("excluded") != null || "absent".equals(node.get("blank")) || Boolean.TRUE.equals(node.get("trim"));
    }

    /** Whether a value a mutation writes holds a keyword that changes how a value is read, at any depth. */
    private static boolean holds(Object value) {
        if (value instanceof List) {
            for (Object item : (List<?>) value) if (holds(item)) return true;
            return false;
        }
        Map<String, Object> map = Json.map(value);
        if (map == null) return false;
        if (readsDifferently(map)) return true;
        for (Object child : map.values()) if (holds(child)) return true;
        return false;
    }

    /**
     * Whether a value is read otherwise than as given anywhere under a node, or can be once a
     * mutation matches, so a schema that never does costs nothing more.
     */
    static boolean readsInput(Object node, Resolver resolve) {
        return Views.someNode(node, resolve, each -> {
            if (readsDifferently(each) || hasObjectField(each, resolve) || Variants.variantsOf(each, resolve) != null) return true;
            for (Views.Write write : Views.writesOf(each, resolve)) if (holds(write.written.part)) return true;
            return false;
        });
    }

    /** Whether a read left a value as it was, which text does when it is equal. */
    private static boolean unchanged(Object found, Object given) {
        return found == given || (found instanceof String && found.equals(given));
    }

    private Object follow(Map<String, Object> reference, Object value, int depth) {
        Map<String, Object> target = Engine.referenceOf(reference, resolve);
        // Validating fails closed at the same depth, so nothing past it needs reading.
        if (target == null || depth >= Engine.MAX_REFERENCE_DEPTH) return value;
        if (!(value instanceof Map || value instanceof List)) return read(target, value, depth + 1);
        if (known == null) known = new IdentityHashMap<>();
        Map<Object, Object> byNode = known.get(value);
        if (byNode == null) known.put(value, byNode = new IdentityHashMap<>());
        if (!byNode.containsKey(target)) {
            Object read = read(target, value, depth + 1);
            byNode.put(target, read);
        }
        return byNode.get(target);
    }

    private Object fieldsOf(Map<String, Object> node, Map<?, ?> value, int depth) {
        Map<String, Object> properties = Json.map(node.get("properties"));
        Object additional = node.get("additionalProperties");
        Map<String, Object> copy = null;
        List<String> empty = null;
        for (Map.Entry<?, ?> entry : value.entrySet()) {
            String key = String.valueOf(entry.getKey());
            Object given = entry.getValue();
            Object field = properties != null && properties.containsKey(key) ? properties.get(key) : additional;
            if (!(field instanceof Map)) continue;
            boolean absent = (!keepExcluded && isExcluded(field))
                || (isBlank(given) && "absent".equals(Json.get(Engine.resolveNode(field, resolve), "blank")));
            Object found = absent ? null : read(field, given, depth);
            if (!absent && properties != null && properties.containsKey(key) && found instanceof Map && ((Map<?, ?>) found).isEmpty()
                    && holdsObject(field, resolve)) {
                if (empty == null) empty = new ArrayList<>();
                empty.add(key);
            }
            if (!absent && unchanged(found, given)) continue;
            if (copy == null) copy = new LinkedHashMap<>(Json.map(value));
            if (absent) copy.remove(key);
            else copy.put(key, found);
        }
        if (empty != null) {
            List<String> untouched = notAskedFor(node, copy != null ? copy : Json.map(value), empty);
            if (!untouched.isEmpty()) {
                if (copy == null) copy = new LinkedHashMap<>(Json.map(value));
                copy.keySet().removeAll(untouched);
            }
        }
        return copy != null ? copy : value;
    }

    /**
     * Of an object's keys whose own object holds nothing, as a form's untouched group does, those that nothing
     * asks for, which are not there. One that is asked for is there, and so can bring others in turn.
     */
    private static List<String> notAskedFor(Map<String, Object> node, Map<String, Object> value, List<String> empty) {
        Map<String, Object> held = new LinkedHashMap<>(value);
        held.keySet().removeAll(empty);
        List<String> left = empty;
        int before;
        do {
            before = left.size();
            Map<String, String> required = Engine.requiredKeys(node, held);
            List<String> still = new ArrayList<>();
            for (String key : left) {
                if (required.containsKey(key)) held.put(key, value.get(key));
                else still.add(key);
            }
            left = still;
        } while (!left.isEmpty() && left.size() < before);
        return left;
    }

    private Object under(Object given, Object value, int depth) {
        Map<String, Object> node = Json.map(given);
        if (node == null) return value;
        if (node.get("schema") instanceof String) return follow(node, value, depth);
        Map<String, Object> variant = Variants.variantFor(node, value, resolve);
        if (variant != null) {
            // Fields of a variant the value is not are left over from another choice, as an excluded one is.
            List<String> stray = keepExcluded ? List.of() : Variants.strayFields(node, value, resolve);
            Object own = value;
            if (!stray.isEmpty()) {
                Map<String, Object> copy = new LinkedHashMap<>(Json.map(value));
                for (String key : stray) copy.remove(key);
                own = copy;
            }
            return read(variant, own, depth);
        }
        if (node.get("oneOf") instanceof List) {
            Object branch = Engine.soleBranch(node, value, resolve);
            if (branch != null) return read(branch, value, depth);
            Taken took = settling ? takenFor(node, value) : null;
            return took != null ? read(took.branch, took.read, depth) : value;
        }
        if (value instanceof String) return Boolean.TRUE.equals(node.get("trim")) ? trim((String) value) : value;
        if (value instanceof List) {
            if (!(node.get("items") instanceof Map)) return value;
            List<?> list = (List<?>) value;
            List<Object> items = new ArrayList<>(list.size());
            boolean same = true;
            for (Object item : list) {
                Object read = read(node.get("items"), item, depth);
                same = same && unchanged(read, item);
                items.add(read);
            }
            return same ? value : items;
        }
        return value instanceof Map ? fieldsOf(node, (Map<?, ?>) value, depth) : value;
    }

    private Taken takenFor(Object node, Object value) {
        Map<Object, Taken> byValue = taken == null ? null : taken.get(node);
        return byValue == null ? null : byValue.get(value);
    }

    private Object read(Object node, Object value, int depth) {
        if (value == null || value == ConditionReader.ABSENT) return value;
        // Text, a number or a boolean under a node that follows no reference, chooses no branch and has no mutations
        // is read as given, or trimmed when the node says so, with no walk.
        if (node instanceof Map && !(value instanceof Map || value instanceof List)) {
            Map<?, ?> plain = (Map<?, ?>) node;
            if (plain.get("schema") == null && plain.get("oneOf") == null && plain.get("mutations") == null) {
                return value instanceof String && Boolean.TRUE.equals(plain.get("trim")) ? trim((String) value) : value;
            }
        }
        // It was read before it was judged, so the mutations that match it now are those that did.
        if (settling) return under(adjust.apply(node, value), value, depth);
        int rounds = node instanceof Map && ((Map<?, ?>) node).get("mutations") instanceof List
            ? ((List<?>) ((Map<?, ?>) node).get("mutations")).size() : 0;
        Object rules = adjust.apply(node, value);
        for (int round = 0; round < rounds; round++) {
            Object found = under(rules, value, depth);
            if (unchanged(found, value)) return found;
            Object next = adjust.apply(node, found);
            if (next == rules) return found;
            rules = next;
        }
        return under(rules, value, depth);
    }

    /** The value as a node's rules see it, sharing what it leaves unchanged. */
    Object read(Object node, Object value) {
        return read(node, value, 0);
    }

    /** Whether the field at a path from a node, or one it sits in, is excluded, for a value already read. */
    boolean excludes(Object node, List<String> path, Object value) {
        Object current = node;
        Object at = value;
        for (String part : path) {
            Object rules = adjust.apply(current, at);
            for (int depth = 0; rules instanceof Map && ((Map<?, ?>) rules).get("schema") instanceof String
                    && depth < Engine.MAX_REFERENCE_DEPTH; depth++) {
                rules = adjust.apply(Engine.referenceOf(Json.map(rules), resolve), at);
            }
            Map<String, Object> properties = Json.map(Json.get(Engine.resolveNode(rules, resolve, at), "properties"));
            current = properties == null ? null : properties.get(part);
            // Neither an excluded field applies, nor one of a variant the value does not say it is.
            if (isExcluded(current)) return true;
            if (current == null && rules instanceof Map && Variants.ofVariant(Json.map(rules), part, resolve)) return true;
            at = Json.get(at, part);
        }
        return false;
    }

    /** Notes the branch that took a value under a {@code oneOf} its kind could not choose from, and the value as that branch read it. */
    void took(Object node, Object value, Object branch, Object read) {
        if (taken == null) taken = new IdentityHashMap<>();
        Map<Object, Taken> byValue = taken.get(node);
        if (byValue == null) taken.put(node, byValue = new IdentityHashMap<>());
        byValue.put(value, new Taken(branch, read));
        differs = differs || !unchanged(read, value);
    }

    /** What validating answers with: a value already read and judged, with each branch noted reading its part. */
    Object settled(Object node, Object value) {
        if (!differs) return value;
        known = null;
        settling = true;
        try {
            return read(node, value, 0);
        } finally {
            settling = false;
            known = null;
        }
    }
}

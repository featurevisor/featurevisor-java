package com.featurevisor.schemas;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/** What a handle derives from its node: constraints, choices, what a field renders as, field order and annotations. */
final class Derived {
    private Derived() {}

    /**
     * The branch a nullable field's rules come from: a {@code oneOf} whose other
     * branches only allow {@code null}, such as {@code oneOf: [{ type: string }, { const: null }]}.
     */
    static Map<String, Object> nonNullBranch(Map<String, Object> node, Resolver resolve) {
        return nonNullBranch(node, resolve, null);
    }

    /** The same for a value, whose variant a branch can have. */
    static Map<String, Object> nonNullBranch(Map<String, Object> node, Resolver resolve, Object value) {
        if (!(node.get("oneOf") instanceof List)) return node;
        List<Map<String, Object>> branches = new ArrayList<>();
        for (Object branch : (List<?>) node.get("oneOf")) {
            Map<String, Object> resolved = Engine.resolveNode(branch, resolve, value);
            if (resolved == null) continue;
            if (resolved.containsKey("const") && resolved.get("const") == null) continue;
            branches.add(resolved);
        }
        return branches.size() == 1 ? branches.get(0) : null;
    }

    /** The branch that holds the rules of a nullable node, or null for a node that is not one. */
    static Map<String, Object> nullableOf(Map<String, Object> node, Resolver resolve, Object value) {
        return node.get("oneOf") instanceof List ? nonNullBranch(node, resolve, value) : null;
    }

    /** The node a field's rules are read from: what it references, and a nullable one's other branch. */
    private static Map<String, Object> rulesOf(Object node, Resolver resolve) {
        Map<String, Object> resolved = Engine.resolveNode(node, resolve);
        return resolved == null ? null : nonNullBranch(resolved, resolve);
    }

    static boolean isObjectNode(Map<String, Object> node) {
        if (node == null) return false;
        Object type = node.get("type");
        return "object".equals(type) || (type == null && node.get("properties") instanceof Map);
    }

    /** Whether a node takes {@code null}: a {@code const: null}, an {@code enum} listing it, or a {@code oneOf} branch that does. */
    static boolean takesNull(Object node, Resolver resolve, Seen seen) {
        Map<String, Object> resolved = Engine.resolveNode(node, resolve);
        if (resolved == null || !seen.add(resolved)) return false;
        if (resolved.containsKey("const")) return resolved.get("const") == null;
        if (resolved.get("enum") instanceof List) return ((List<?>) resolved.get("enum")).contains(null);
        if (resolved.get("oneOf") instanceof List) {
            for (Object branch : (List<?>) resolved.get("oneOf")) if (takesNull(branch, resolve, seen)) return true;
        }
        return false;
    }

    /**
     * Whether choices are a box to tick: booleans, null aside, with one answer, such as {@code const: true} for
     * accepting terms. Two answers, {@code true} and {@code false}, are a yes or no question, which no unticked box
     * can answer.
     */
    private static boolean isBox(List<Object> values) {
        if (values == null) return false;
        boolean some = false;
        for (Object value : values) {
            if (value instanceof Boolean) some = true;
            else if (value != null) return false;
        }
        return some && !(values.contains(true) && values.contains(false));
    }

    /**
     * Whether an input left empty fails a field's rules, as {@code required} tells a
     * browser. An unchecked box reads as false and a required list with nothing
     * chosen as an empty list, so each passes unless its rules say otherwise.
     */
    private static boolean emptyFails(Map<String, Object> rules, Resolver resolve) {
        if ("array".equals(rules.get("type"))) return rules.get("minItems") instanceof Number && Json.number(rules.get("minItems")) > 0;
        List<Object> values = valuesOf(rules, resolve);
        if (values == null) return !"boolean".equals(rules.get("type"));
        return !isBox(values) || !values.contains(false);
    }

    private static Integer integer(Object value) {
        return value instanceof Number ? (int) Math.min(Integer.MAX_VALUE, Json.number(value)) : null;
    }

    /** A computed limit as the number it is, whole where it is, so a bound of 5 is not 5.0. */
    private static Number tidy(double number) {
        return number == Math.rint(number) && Math.abs(number) < 9007199254740992.0 ? (Number) (long) number : (Number) number;
    }

    /**
     * The limit a number's rules set towards one end, as the bound with the exclusive bound taken in. An
     * integer above an exclusive bound starts at the next one, and a multiple at the next multiple,
     * since a browser counts steps from {@code min}.
     */
    private static Number limit(Number bound, Number exclusive, boolean integer, Double step, boolean up) {
        double towards = up ? 1 : -1;
        Double tightest = null;
        if (bound != null) tightest = bound.doubleValue();
        if (exclusive != null) {
            double each = integer && Json.isInteger(exclusive) ? exclusive.doubleValue() + towards : exclusive.doubleValue();
            tightest = tightest == null ? each : up ? Math.max(tightest, each) : Math.min(tightest, each);
        }
        if (tightest == null) return null;
        // Adding zero turns the -0 that rounding up a negative can give into 0.
        if (step == null) return bound != null && exclusive == null ? bound : tidy(tightest);
        double rounded = up ? Math.ceil(tightest / step) : Math.floor(tightest / step);
        return tidy(rounded * step + 0.0);
    }

    /** A number's {@code min}, {@code max} and {@code step}. */
    private static Number[] rangeOf(Map<String, Object> rules) {
        Number[] each = Engine.numbersOf(rules);
        boolean integer = "integer".equals(rules.get("type"));
        boolean multiple = each[4] != null && each[4].doubleValue() != 0;
        if (each[2] == null && each[3] == null && !multiple && !integer) return new Number[] {each[0], each[1], null};
        Double step = integer ? (multiple ? each[4].doubleValue() : 1.0) : null;
        return new Number[] {limit(each[0], each[2], integer, step, true), limit(each[1], each[3], integer, step, false),
            step == null ? null : (multiple ? each[4] : (Number) 1)};
    }

    static FieldConstraints constraints(Object node, boolean required, Resolver resolve) {
        Map<String, Object> resolved = Engine.resolveNode(node, resolve);
        Map<String, Object> rules = resolved == null ? null : nonNullBranch(resolved, resolve);
        boolean isRequired = required && !takesNull(resolved, resolve, new Seen()) && (rules == null || emptyFails(rules, resolve));
        if (rules == null) return isRequired ? new FieldConstraints(true, null, null, null, null, null, false, null, null) : FieldConstraints.NONE;
        Object type = rules.get("type");
        Integer minLength = null, maxLength = null;
        Number min = null, max = null, step = null;
        boolean multiple = false;
        Number minItems = null, maxItems = null;
        if ("string".equals(type)) {
            minLength = integer(rules.get("minLength"));
            maxLength = integer(rules.get("maxLength"));
        } else if ("integer".equals(type) || "number".equals(type)) {
            Number[] range = rangeOf(rules);
            min = range[0];
            max = range[1];
            step = range[2];
        } else if ("array".equals(type)) {
            multiple = true;
            // So an add button can stop at the limit and a counter say "3 of 20".
            if (rules.get("minItems") instanceof Number) minItems = (Number) rules.get("minItems");
            if (rules.get("maxItems") instanceof Number) maxItems = (Number) rules.get("maxItems");
        }
        return new FieldConstraints(isRequired, minLength, maxLength, min, max, step, multiple, minItems, maxItems);
    }

    /**
     * What {@code read} makes of each field of an object, by dot path, nested objects
     * included and lists left to their rows' handles. A field it reads null for has no entry.
     */
    private static <T> Map<String, T> byPath(Object node, Resolver resolve, BiFunction<Object, Boolean, T> read) {
        Map<String, Object> resolved = rulesOf(node, resolve);
        Map<String, T> result = new LinkedHashMap<>();
        if (isObjectNode(resolved)) walk(resolved, "", resolve, read, result, new Seen());
        return Collections.unmodifiableMap(result);
    }

    private static <T> void walk(Map<String, Object> node, String prefix, Resolver resolve,
            BiFunction<Object, Boolean, T> read, Map<String, T> result, Seen seen) {
        // The objects on the way to this one, so a schema that comes back to itself stops,
        // while one used by two fields, such as an address, is walked for each.
        if (!seen.add(node)) return;
        try {
            walkFields(node, prefix, resolve, read, result, seen);
        } finally {
            seen.remove(node);
        }
    }

    private static <T> void walkFields(Map<String, Object> node, String prefix, Resolver resolve,
            BiFunction<Object, Boolean, T> read, Map<String, T> result, Seen seen) {
        Map<String, Object> properties = Json.map(node.get("properties"));
        if (properties == null) return;
        List<?> required = node.get("required") instanceof List ? (List<?>) node.get("required") : List.of();
        for (Map.Entry<String, Object> entry : properties.entrySet()) {
            String path = Paths.joinKey(prefix, entry.getKey());
            T found = read.apply(entry.getValue(), required.contains(entry.getKey()));
            if (found != null) result.put(path, found);
            Map<String, Object> child = rulesOf(entry.getValue(), resolve);
            if (isObjectNode(child)) walk(child, path, resolve, read, result, seen);
        }
    }

    /** An object's fields' constraints by dot path. */
    static Map<String, FieldConstraints> fieldConstraints(Object node, Resolver resolve) {
        return byPath(node, resolve, (property, required) -> constraints(property, required, resolve));
    }

    /**
     * A node's choices in the order its rules list them, each as its value with
     * what the schema says about it: an {@code enum} value's entry in the
     * {@code options} annotation beside it, or a {@code const} branch's own
     * annotations in a {@code oneOf} of consts. Null when the node lists no
     * choices. A multiple select's choices are its items'.
     */
    private static List<SchemaOption> choicesOf(Object node, Resolver resolve, boolean branch, Seen seen) {
        Map<String, Object> resolved = Engine.resolveNode(node, resolve);
        // The nodes on the way, so a loop stops while two branches naming one schema both count.
        if (resolved == null || !seen.add(resolved)) return null;
        try {
            return choicesFrom(node, resolved, resolve, branch, seen);
        } finally {
            seen.remove(resolved);
        }
    }

    private static List<SchemaOption> choicesFrom(Object node, Map<String, Object> resolved, Resolver resolve,
            boolean branch, Seen seen) {
        if (resolved.get("enum") instanceof List) {
            List<SchemaOption> choices = new ArrayList<>();
            for (Object value : (List<?>) resolved.get("enum")) choices.add(new SchemaOption(value, Engine.optionEntry(resolved, value)));
            return choices;
        }
        if (resolved.containsKey("const")) {
            return List.of(new SchemaOption(resolved.get("const"), branch ? Engine.annotationsOf(node, resolve) : null));
        }
        if (resolved.get("oneOf") instanceof List) {
            // Only a list of choices gives its branches' annotations to the choices. Any other branch's are a field's.
            boolean list = Engine.isConstList(resolved, resolve);
            List<SchemaOption> choices = new ArrayList<>();
            for (Object each : (List<?>) resolved.get("oneOf")) {
                List<SchemaOption> found = choicesOf(each, resolve, list, seen);
                if (found == null) return null;
                for (SchemaOption option : found) {
                    boolean listed = false;
                    for (SchemaOption other : choices) if (Json.same(other.getValue(), option.getValue())) listed = true;
                    if (!listed) choices.add(option);
                }
            }
            return choices;
        }
        if ("array".equals(resolved.get("type")) && resolved.containsKey("items")) {
            return choicesOf(resolved.get("items"), resolve, false, seen);
        }
        return null;
    }

    private static List<Object> valuesOf(Object node, Resolver resolve) {
        List<SchemaOption> choices = choicesOf(node, resolve, false, new Seen());
        if (choices == null) return null;
        List<Object> values = new ArrayList<>();
        for (SchemaOption choice : choices) values.add(choice.getValue());
        return values;
    }

    /** A node's own choices, empty when it lists none. */
    static List<SchemaOption> options(Object node, Resolver resolve) {
        List<SchemaOption> choices = choicesOf(node, resolve, false, new Seen());
        return choices == null ? List.of() : Collections.unmodifiableList(choices);
    }

    /** An object's fields' choices by dot path, only for fields that list some. */
    static Map<String, List<SchemaOption>> fieldOptions(Object node, Resolver resolve) {
        return byPath(node, resolve, (property, required) -> {
            List<SchemaOption> choices = choicesOf(property, resolve, false, new Seen());
            return choices == null ? null : Collections.unmodifiableList(choices);
        });
    }

    /**
     * Orders names by their Unicode code points, which every SDK can do whatever its
     * strings' encoding, where {@code String.compareTo} compares UTF-16 units.
     */
    static int compareNames(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            int x = a.codePointAt(i);
            int y = b.codePointAt(j);
            if (x != y) return Integer.compare(x, y);
            i += Character.charCount(x);
            j += Character.charCount(y);
        }
        return (i < a.length() ? 1 : 0) - (j < b.length() ? 1 : 0);
    }

    /** The keys of an object's fields, the ones its {@code order} lists first, then the rest in name order. */
    static List<String> fieldKeys(Object node, Resolver resolve) {
        Map<String, Object> resolved = rulesOf(node, resolve);
        Map<String, Object> properties = resolved == null ? null : Json.map(resolved.get("properties"));
        if (properties == null) return List.of();
        Map<String, Object> annotations = Engine.annotationsOf(node, resolve);
        Object order = annotations != null && annotations.get("order") != null ? annotations.get("order")
            : Json.get(resolved.get("annotations"), "order");
        List<String> ordered = new ArrayList<>();
        if (order instanceof List) {
            for (Object key : (List<?>) order) {
                if (key instanceof String && properties.containsKey(key) && !ordered.contains(key)) ordered.add((String) key);
            }
        }
        List<String> rest = new ArrayList<>();
        for (String key : properties.keySet()) if (!ordered.contains(key)) rest.add(key);
        rest.sort(Derived::compareNames);
        ordered.addAll(rest);
        return Collections.unmodifiableList(ordered);
    }

    /** Whether an object takes keys its {@code properties} do not list: any, for one without {@code properties}. */
    static boolean allowsOtherKeys(Object node, Resolver resolve) {
        Map<String, Object> resolved = rulesOf(node, resolve);
        if (resolved == null) return false;
        Object additional = resolved.get("additionalProperties");
        boolean truthy = additional != null && !Boolean.FALSE.equals(additional);
        return truthy || !(resolved.get("properties") instanceof Map);
    }

    /** A node's annotations, over those of a schema it references. */
    static Map<String, Object> annotations(Object node, Resolver resolve) {
        Map<String, Object> annotations = Engine.annotationsOf(node, resolve);
        return annotations == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(annotations));
    }

    /** What a node's rules say a field renders as, or null for a {@code oneOf} of shapes. */
    static RenderAs renderAs(Object node, Resolver resolve) {
        return renderAs(node, resolve, new Seen());
    }

    /** With the nodes on the way, so a schema that comes back to itself, such as a list of such lists, stops. */
    private static RenderAs renderAs(Object node, Resolver resolve, Seen seen) {
        Map<String, Object> resolved = Engine.resolveNode(node, resolve);
        if (resolved == null || !seen.add(resolved)) return null;
        try {
            return renderAsOf(resolved, resolve, seen);
        } finally {
            seen.remove(resolved);
        }
    }

    private static RenderAs renderAsOf(Map<String, Object> resolved, Resolver resolve, Seen seen) {
        if (resolved.get("enum") instanceof List || resolved.containsKey("const") || Engine.isConstList(resolved, resolve)) {
            return isBox(valuesOf(resolved, resolve)) ? RenderAs.BOOLEAN : RenderAs.SELECT;
        }
        if (resolved.get("oneOf") instanceof List) {
            // A nullable field is what its other branch is.
            Map<String, Object> rules = nonNullBranch(resolved, resolve);
            return rules == null ? null : renderAs(rules, resolve, seen);
        }
        Object type = resolved.get("type");
        if ("string".equals(type)) {
            Object format = resolved.get("format");
            return "date".equals(format) ? RenderAs.DATE : "date-time".equals(format) ? RenderAs.DATE_TIME
                : "semver".equals(format) ? RenderAs.VERSION : RenderAs.TEXT;
        }
        if ("array".equals(type)) return renderAs(resolved.get("items"), resolve, seen) == RenderAs.SELECT ? RenderAs.MULTISELECT : RenderAs.LIST;
        if ("integer".equals(type) || "number".equals(type)) return RenderAs.NUMBER;
        if ("boolean".equals(type)) return RenderAs.BOOLEAN;
        return isObjectNode(resolved) ? RenderAs.OBJECT : null;
    }
}

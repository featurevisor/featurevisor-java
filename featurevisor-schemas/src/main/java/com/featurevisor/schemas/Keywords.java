package com.featurevisor.schemas;

import com.featurevisor.sdk.ConditionReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Limits and choices a schema reads when it validates, from an attribute, a variable or a table,
 * rather than holds. {@link ConditionReader#ABSENT} stands for no value throughout.
 */
final class Keywords {
    private Keywords() {}

    /** Reads an attribute, a global variable or a feature's variable in the schema's evaluation, or answers no value. */
    @FunctionalInterface
    interface Reader {
        Object read(Map<String, Object> source);
    }

    /** The keywords whose value a schema can read when it validates, rather than hold. */
    static final List<String> READ_KEYWORDS = Arrays.asList("minimum", "maximum", "exclusiveMinimum", "exclusiveMaximum",
        "minLength", "maxLength", "minItems", "maxItems", "enum");
    /** Those that hold a number and cannot read one, or text, in this release. */
    private static final List<String> FIXED_KEYWORDS = Arrays.asList("multipleOf", "pattern", "uniqueItems", "type");
    private static final List<String> SOURCE_KEYS = Arrays.asList("attribute", "variable", "feature", "path", "lookup", "key",
        "ifMissing");
    /** What a source outside the schema is named by. */
    private static final List<String> SOURCE_FIELDS = Arrays.asList("attribute", "variable", "feature", "path");

    /** Why a read gave no value a keyword can use. */
    static final class Problem {
        final String code;
        final String keyword;
        final String read;

        Problem(String code, String keyword, String read) {
            this.code = code;
            this.keyword = keyword;
            this.read = read;
        }
    }

    /** A node's keywords with every read replaced by its value. */
    static final class Resolved {
        final Map<String, Object> rules;
        Problem problem;
        /** What {@code ifMissing: skip} left out, as keyword and read. */
        final List<String[]> skipped = new ArrayList<>();

        Resolved(Map<String, Object> rules) {
            this.rules = rules;
        }
    }

    /** Whether a keyword's value is a read, since no keyword that can be one holds a map otherwise. */
    static boolean isRead(Object value) {
        return value instanceof Map;
    }

    /** The keywords of a node that read their value. */
    static List<String> readKeywords(Map<String, Object> node) {
        List<String> names = null;
        for (String keyword : READ_KEYWORDS) {
            if (!isRead(node.get(keyword))) continue;
            if (names == null) names = new ArrayList<>();
            names.add(keyword);
        }
        return names == null ? List.of() : names;
    }

    /** Whether an annotation's {@code default} is a read: a map that names one, on a field that is no object. */
    static boolean isDefaultRead(Map<String, Object> node) {
        Object value = Json.get(node.get("annotations"), "default");
        if (!(value instanceof Map) || "object".equals(node.get("type"))) return false;
        Map<?, ?> map = (Map<?, ?>) value;
        for (Object key : map.keySet()) if (!SOURCE_KEYS.contains(key)) return false;
        return map.containsKey("attribute") || map.containsKey("variable") || map.containsKey("lookup");
    }

    /**
     * What a lookup's table or key holds that this release does not know, as the text to add to the
     * keyword's path, or null when it holds nothing unknown: a source, or the one thing only it can be,
     * a {@code table} or an {@code input}.
     */
    private static String unsupportedPart(Object part, String own) {
        if (!(part instanceof Map)) return "";
        Map<?, ?> map = (Map<?, ?>) part;
        for (Object key : map.keySet()) if (!own.equals(key) && !SOURCE_FIELDS.contains(key)) return "." + key;
        return map.containsKey("attribute") || map.containsKey("variable") || map.containsKey(own) ? null : "";
    }

    /**
     * The part of a node's reads this release does not know, as a keyword's path, such as
     * {@code maximum.sum}, or null. A source, or a way to treat a missing one, from a newer release
     * fails closed, as a newer keyword does.
     */
    static String unsupportedRead(Map<String, Object> node) {
        for (String keyword : FIXED_KEYWORDS) if (isRead(node.get(keyword))) return keyword;
        for (String keyword : readKeywords(node)) {
            Map<?, ?> source = (Map<?, ?>) node.get(keyword);
            for (Object key : source.keySet()) if (!SOURCE_KEYS.contains(key)) return keyword + "." + key;
            if (source.containsKey("lookup")) {
                String table = unsupportedPart(source.get("lookup"), "table");
                if (table != null) return keyword + ".lookup" + table;
                String key = unsupportedPart(source.get("key"), "input");
                if (key != null) return keyword + ".key" + key;
            } else if (!source.containsKey("attribute") && !source.containsKey("variable")) {
                return keyword;
            }
            Object ifMissing = source.get("ifMissing");
            if (ifMissing != null && !"fail".equals(ifMissing) && !"skip".equals(ifMissing)
                    && !(ifMissing instanceof Map && ((Map<?, ?>) ifMissing).containsKey("value"))) {
                return keyword + ".ifMissing";
            }
        }
        return null;
    }

    /**
     * What a source gives: an input of the object around the field, an entry of a table by a key of
     * any kind, or what the SDK reads. {@link ConditionReader#ABSENT} without a value.
     */
    static Object readSource(Map<String, Object> source, Reader read, Object around) {
        if (source.get("input") instanceof String) return Engine.readInput(around, (String) source.get("input"));
        if (!(source.get("lookup") instanceof Map)) return read.read(source);
        Map<String, Object> lookup = Json.map(source.get("lookup"));
        Object key = source.get("key") instanceof Map ? readSource(Json.map(source.get("key")), read, around) : ConditionReader.ABSENT;
        if (!(key instanceof String || key instanceof Number || key instanceof Boolean)) return ConditionReader.ABSENT;
        Object table = lookup.get("table") instanceof Map ? lookup.get("table") : read.read(lookup);
        if (!(table instanceof Map)) return ConditionReader.ABSENT;
        String name = key instanceof Number ? Json.numberText((Number) key) : String.valueOf(key);
        Map<?, ?> entries = (Map<?, ?>) table;
        return entries.containsKey(name) ? entries.get(name) : ConditionReader.ABSENT;
    }

    /** The fields of the object around a field that a source reads, through a lookup's key. */
    static void inputsOfSource(Object source, java.util.function.Consumer<String> found) {
        if (!(source instanceof Map)) return;
        Map<?, ?> map = (Map<?, ?>) source;
        if (map.get("input") instanceof String) found.accept((String) map.get("input"));
        inputsOfSource(map.get("key"), found);
    }

    /** A source in words, for a diagnostic. */
    static String describeSource(Map<String, Object> source) {
        if (source.get("lookup") instanceof Map) {
            Map<String, Object> lookup = Json.map(source.get("lookup"));
            String table = lookup.get("table") instanceof Map ? "a table" : describeSource(lookup);
            return "the entry of " + table + " for "
                + (source.get("key") instanceof Map ? describeSource(Json.map(source.get("key"))) : "no key");
        }
        if (source.get("input") != null) return "input " + Json.stringify(source.get("input"));
        if (source.get("attribute") != null) return "attribute " + Json.stringify(source.get("attribute"));
        return source.get("feature") == null
            ? "variable " + Json.stringify(source.get("variable"))
            : "variable " + Json.stringify(source.get("variable")) + " of feature " + Json.stringify(source.get("feature"));
    }

    /** Whether a value that was read can be a keyword's: a finite bound, a whole length or count, or a list. */
    private static boolean fits(String keyword, Object value) {
        if (keyword.equals("enum")) return value instanceof List;
        if (!Json.isFiniteNumber(value)) return false;
        return keyword.endsWith("imum") || (Json.isInteger(value) && Json.number(value) >= 0);
    }

    private static boolean noValue(Object value) {
        return value == ConditionReader.ABSENT || value == null;
    }

    /**
     * A node's keywords with each read answered. It stops at the first read with no value the keyword
     * can use, unless the read says to skip the keyword or what to use instead. {@code null} counts as
     * no value, since no keyword takes it.
     */
    /** Whether a source is a lookup keyed by a field of the object around, which has no value yet. */
    private static boolean waitsForKey(Map<String, Object> source, Object around) {
        if (!(source.get("lookup") instanceof Map) || !(source.get("key") instanceof Map)) return false;
        Object input = ((Map<?, ?>) source.get("key")).get("input");
        if (!(input instanceof String)) return false;
        return noValue(Engine.readInput(around, (String) input));
    }

    static Resolved resolveKeywords(Map<String, Object> node, List<String> names, Reader read, Object around) {
        Map<String, Object> rules = new LinkedHashMap<>(node);
        Resolved resolved = new Resolved(rules);
        for (String keyword : names) {
            Map<String, Object> source = Json.map(node.get(keyword));
            Object value = readSource(source, read, around);
            if (noValue(value)) {
                Object ifMissing = source.get("ifMissing");
                // A form not filled in yet has no value for a field a lookup is keyed by, which is no fault of the
                // schema's, so the limit waits for it, as an entry waits, and says nothing. A value ifMissing gives
                // is what the author said to use without one.
                if (!(ifMissing instanceof Map) && waitsForKey(source, around)) {
                    rules.remove(keyword);
                    continue;
                }
                if ("skip".equals(ifMissing)) {
                    resolved.skipped.add(new String[] {keyword, describeSource(source)});
                    rules.remove(keyword);
                    continue;
                }
                if (!(ifMissing instanceof Map)) {
                    resolved.problem = new Problem("schema_read_missing", keyword, describeSource(source));
                    return resolved;
                }
                value = ((Map<?, ?>) ifMissing).get("value");
            }
            if (!fits(keyword, value)) {
                resolved.problem = new Problem("schema_read_invalid", keyword, describeSource(source));
                return resolved;
            }
            rules.put(keyword, value);
        }
        return resolved;
    }

    /**
     * A node as a form reads it: each keyword with its value, and without the ones whose value is
     * missing or does not fit, which validating reports. An annotation's {@code default} that is read
     * is answered too, or left out.
     */
    static Map<String, Object> describeKeywords(Map<String, Object> node, Reader read, Object around) {
        Map<String, Object> described = node;
        for (String keyword : readKeywords(node)) {
            Resolved resolved = resolveKeywords(node, List.of(keyword), read, around);
            if (described == node) described = new LinkedHashMap<>(node);
            if (resolved.problem != null || !resolved.rules.containsKey(keyword)) described.remove(keyword);
            else described.put(keyword, resolved.rules.get(keyword));
        }
        if (isDefaultRead(node)) {
            Map<String, Object> annotations = new LinkedHashMap<>(Json.map(node.get("annotations")));
            Map<String, Object> source = Json.map(annotations.get("default"));
            Object value = readSource(source, read, around);
            if (noValue(value) && source.get("ifMissing") instanceof Map) value = ((Map<?, ?>) source.get("ifMissing")).get("value");
            if (noValue(value)) annotations.remove("default");
            else annotations.put("default", value);
            if (described == node) described = new LinkedHashMap<>(node);
            described.put("annotations", annotations);
        }
        return described;
    }
}

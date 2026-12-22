package com.featurevisor.sdk;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Conditions this SDK can read. A comparison of a kind, with an operator, or with a key it
 * does not know was written for a newer release. Matching it anyway would answer without that
 * part, and {@code not} around such an answer would match everyone, so its whole conditions
 * block does not match instead, as unparseable conditions do.
 *
 * <p>Only shapes a newer release could write count. Segment keys, {@code *} and values that
 * are not objects keep the answers they have always had.
 */
final class Supported {
    static final String CODE = "condition_unsupported";

    /** The keys each kind of comparison may have. */
    private static final Map<String, Set<String>> KEYS = Map.of(
        "attribute", Set.of("attribute", "operator", "value", "valueFrom", "regexFlags"),
        "variable", Set.of("variable", "feature", "path", "operator", "value", "valueFrom", "regexFlags"),
        "feature", Set.of("feature", "enabled", "variation"));
    /** What {@code valueFrom} reads, with the keys each source takes. */
    private static final Map<String, Set<String>> SOURCES = Map.of(
        "attribute", Set.of("attribute"),
        "variable", Set.of("variable", "path"),
        "feature", Set.of("feature", "variable", "path"));

    /** A package's reads, such as {@code input}, take these beside their own key. */
    private static final Set<String> READER_KEYS = Set.of("operator", "value", "valueFrom", "regexFlags");

    private static final List<String> GROUPS = List.of("and", "or", "not");
    private static final List<String> KINDS = List.of("attribute", "variable", "feature");
    /** {@code { feature, variable }} reads a feature's variable, so {@code feature} decides first. */
    private static final List<String> SOURCE_KINDS = List.of("feature", "attribute", "variable");

    private Supported() {}

    /**
     * The first construct in {@code conditions} this SDK does not know, described for a
     * diagnostic, or null when it knows them all. {@code readers} are the package reads a caller
     * answers, or null.
     */
    static String find(Object conditions, Map<String, ?> readers) {
        return find(conditions, readers, true, shortcutReader(readers));
    }

    /**
     * As {@link #find}, with every record walked key by key and no shortcut taken, so tests can
     * check that the shortcuts answer as the walk does.
     */
    static String findKeyByKey(Object conditions, Map<String, ?> readers) {
        return find(conditions, readers, false, null);
    }

    private static String find(Object conditions, Map<String, ?> readers, boolean shortcuts, String reader) {
        if (conditions instanceof List) {
            for (Object entry : (List<?>) conditions) {
                String found = find(entry, readers, shortcuts, reader);
                if (found != null) return found;
            }
            return null;
        }
        if (!(conditions instanceof Map)) return null;
        Map<?, ?> record = (Map<?, ?>) conditions;
        if (shortcuts) {
            // Nearly every record a released CLI writes is a group or a plain comparison. Each is
            // known from its size and a few lookups, with nothing built, where the walk below
            // looks for groups, then kinds, then goes through the keys one by one.
            int size = record.size();
            if (size == 1) {
                Object children = groupChildren(record);
                if (children != null) return find(children, readers, true, reader);
            } else if ((size == 2 || size == 3) && plainComparison(record, size, reader)) {
                return null;
            }
        }
        String group = firstKey(record, GROUPS, null);
        if (group != null) {
            Object other = unknownKey(record, Set.of(), group);
            return other != null ? "key " + other : find(record.get(group), readers, shortcuts, reader);
        }
        String kind = firstKey(record, KINDS, readers);
        if (kind == null) return "comparison " + String.join(",", names(record));
        Set<String> known = KEYS.get(kind);
        Object other = known != null ? unknownKey(record, known, null) : unknownKey(record, READER_KEYS, kind);
        if (other != null) return "key " + other;
        Object operator = record.get("operator");
        if (operator instanceof String && Operator.lookup((String) operator) == null) return "operator " + operator;
        if (!record.containsKey("valueFrom")) return null;
        Object from = record.get("valueFrom");
        Map<?, ?> read = from instanceof Map ? (Map<?, ?>) from : Map.of();
        String source = firstKey(read, SOURCE_KINDS, readers);
        Set<String> takes = source == null ? null : SOURCES.get(source);
        // A source names what it reads in text, and a feature's source always names its variable.
        boolean fits = source != null
            && read.get(source) instanceof String
            && unknownKey(read, takes != null ? takes : Set.of(), takes != null ? null : source) == null
            && (!"feature".equals(source) || read.get("variable") instanceof String);
        return fits ? null : "valueFrom " + String.join(",", names(read));
    }

    /** What a record of one key holds when that key is {@code and}, {@code or} or {@code not}, or null. */
    private static Object groupChildren(Map<?, ?> record) {
        Object children = record.get("and");
        if (children == null) children = record.get("or");
        if (children == null) children = record.get("not");
        return children;
    }

    /**
     * Whether a record of two or three keys is a comparison with a known operator and at most a
     * value, such as {@code { attribute, operator, value }}, which holds nothing this SDK does not
     * know. An attribute or a variable takes exactly those keys, and so does the leaf of the
     * {@link #shortcutReader}, if there is one.
     */
    private static boolean plainComparison(Map<?, ?> record, int size, String reader) {
        Object operator = record.get("operator");
        if (!(operator instanceof String) || Operator.lookup((String) operator) == null) return false;
        if (size == 3 && !record.containsKey("value")) return false;
        // With the operator and the value counted, one key is left, which names the kind.
        if (record.containsKey("attribute") || record.containsKey("variable")) return true;
        return reader != null && record.containsKey(reader);
    }

    /**
     * A package's one reader, whose leaves the shortcuts take, as packages pass one. With
     * several, or one named like a key this SDK reads, which could name another kind, null, and
     * their leaves take the walk.
     */
    private static String shortcutReader(Map<String, ?> readers) {
        if (readers == null || readers.size() != 1) return null;
        Object name = readers.keySet().iterator().next();
        return name instanceof String && !OWN_KEYS.contains(name) ? (String) name : null;
    }

    /** Every key a comparison or a group of this SDK can have. */
    private static final Set<String> OWN_KEYS = Set.of("and", "or", "not", "attribute", "variable", "feature",
        "operator", "value", "valueFrom", "regexFlags", "path", "enabled", "variation");

    /**
     * The warning's details for conditions with a construct this SDK does not know. A package
     * that names no key, and a datafile that names no release, leave those details out.
     */
    static Map<String, Object> details(String entityType, String entityKey, String construct,
            String featurevisorVersion) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("entityType", entityType);
        if (entityKey != null) details.put("entityKey", entityKey);
        details.put("construct", construct);
        if (featurevisorVersion != null) details.put("featurevisorVersion", featurevisorVersion);
        return details;
    }

    static String message(Object construct) {
        return "Conditions with " + construct + " are newer than this SDK, so they do not match";
    }

    /**
     * The first of {@code names} a record has as its own key, in that order, or else the first
     * key a package's reader answers.
     */
    private static String firstKey(Map<?, ?> record, List<String> names, Map<String, ?> readers) {
        for (String name : names) if (record.containsKey(name)) return name;
        if (readers != null && !readers.isEmpty()) {
            for (Object key : record.keySet()) if (key instanceof String && readers.containsKey(key)) return (String) key;
        }
        return null;
    }

    /** The first key of a record a set does not list, besides {@code own}. */
    private static Object unknownKey(Map<?, ?> record, Set<String> known, String own) {
        // The first in order of code points, whatever order the record keeps its keys in.
        Object first = null;
        for (Object key : record.keySet()) {
            // JSON has no null keys, but a map built in code can.
            if (key == null) return "null";
            if (key.equals(own) || known.contains(key)) continue;
            if (first == null || byCodePoint(String.valueOf(key), String.valueOf(first)) < 0) first = key;
        }
        return first;
    }

    private static int byCodePoint(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            int x = a.codePointAt(i);
            int y = b.codePointAt(j);
            if (x != y) return Integer.compare(x, y);
            i += Character.charCount(x);
            j += Character.charCount(y);
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }

    private static List<String> names(Map<?, ?> record) {
        List<String> names = new java.util.ArrayList<>(record.size());
        for (Object key : record.keySet()) names.add(String.valueOf(key));
        names.sort(Supported::byCodePoint);
        return names;
    }
}

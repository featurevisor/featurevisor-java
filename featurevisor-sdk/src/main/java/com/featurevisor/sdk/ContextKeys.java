package com.featurevisor.sdk;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * The keys a context_set event lists: the top level keys whose values changed.
 */
final class ContextKeys {
    /** How deep two values are compared. A value nested deeper, such as one that contains itself, counts as changed. */
    private static final int MAX_DEPTH = 64;

    private ContextKeys() {
    }

    /**
     * The top level keys whose values differ between two contexts, compared by value. A merge
     * can change only the keys it carries, given as {@code incoming}, and a replace any key of
     * either context. Null is a value, so a key set to null where it was absent has changed.
     */
    static List<String> changed(Map<String, Object> previous, Map<String, Object> next, Map<String, Object> incoming) {
        List<String> keys = new ArrayList<>();
        if (incoming != null) {
            for (String key : incoming.keySet()) {
                if (!previous.containsKey(key) || !same(previous.get(key), next.get(key), 0)) keys.add(key);
            }
            return keys;
        }
        for (Map.Entry<String, Object> entry : previous.entrySet()) {
            if (!next.containsKey(entry.getKey()) || !same(entry.getValue(), next.get(entry.getKey()), 0)) {
                keys.add(entry.getKey());
            }
        }
        for (String key : next.keySet()) {
            if (!previous.containsKey(key)) keys.add(key);
        }
        return keys;
    }

    /**
     * Whether an attribute keeps its value. Numbers compare by numeric value, so an Integer and
     * a Double holding 30 are the same, maps key by key and lists and arrays item by item. A
     * map, collection or array given again as the same object counts as changed, since it may
     * have been changed in place.
     */
    static boolean same(Object before, Object after, int depth) {
        if (before == after) {
            return before == null || !(before instanceof Map || before instanceof Collection || before.getClass().isArray());
        }
        if (before == null || after == null || depth > MAX_DEPTH) return false;
        if (before instanceof Boolean || after instanceof Boolean) return before.equals(after);
        if (before instanceof Number && after instanceof Number) return sameNumber((Number) before, (Number) after);
        if (before instanceof Map) {
            if (!(after instanceof Map)) return false;
            Map<?, ?> left = (Map<?, ?>) before, right = (Map<?, ?>) after;
            if (left.size() != right.size()) return false;
            for (Map.Entry<?, ?> entry : left.entrySet()) {
                if (!right.containsKey(entry.getKey()) || !same(entry.getValue(), right.get(entry.getKey()), depth + 1)) {
                    return false;
                }
            }
            return true;
        }
        if (isList(before)) {
            if (!isList(after) || length(before) != length(after)) return false;
            Iterator<?> left = items(before), right = items(after);
            while (left.hasNext()) {
                if (!same(left.next(), right.next(), depth + 1)) return false;
            }
            return true;
        }
        return before.getClass() == after.getClass() && before.equals(after);
    }

    private static boolean sameNumber(Number before, Number after) {
        if (integral(before) && integral(after)) {
            return toBigInteger(before).equals(toBigInteger(after));
        }
        if (before instanceof BigDecimal || after instanceof BigDecimal) {
            try {
                return new BigDecimal(before.toString()).compareTo(new BigDecimal(after.toString())) == 0;
            } catch (NumberFormatException error) {
                return false;
            }
        }
        return before.doubleValue() == after.doubleValue();
    }

    private static boolean integral(Number value) {
        return value instanceof Integer || value instanceof Long || value instanceof Short
            || value instanceof Byte || value instanceof BigInteger;
    }

    private static BigInteger toBigInteger(Number value) {
        return value instanceof BigInteger ? (BigInteger) value : BigInteger.valueOf(value.longValue());
    }

    private static boolean isList(Object value) {
        return value instanceof List || value.getClass().isArray();
    }

    private static int length(Object value) {
        return value instanceof Collection ? ((Collection<?>) value).size() : Array.getLength(value);
    }

    private static Iterator<?> items(Object value) {
        if (value instanceof Collection) return ((Collection<?>) value).iterator();
        List<Object> items = new ArrayList<>();
        for (int index = 0; index < Array.getLength(value); index++) items.add(Array.get(value, index));
        return items.iterator();
    }
}

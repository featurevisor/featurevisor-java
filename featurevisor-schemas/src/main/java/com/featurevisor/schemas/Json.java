package com.featurevisor.schemas;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Array;
import com.featurevisor.sdk.ConditionReader;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Values as JSON has them, the way the JavaScript package reads them: maps with
 * string keys, lists, strings, numbers compared as doubles, booleans and null.
 */
final class Json {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private Json() {}

    static boolean isMap(Object value) {
        return value instanceof Map;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object value) {
        return value instanceof Map ? (Map<String, Object>) value : null;
    }

    static List<?> list(Object value) {
        return value instanceof List ? (List<?>) value : null;
    }

    /** A key's value in a map, or null without the key or the map. */
    static Object get(Object map, String key) {
        return map instanceof Map ? ((Map<?, ?>) map).get(key) : null;
    }

    static boolean has(Object map, String key) {
        return map instanceof Map && ((Map<?, ?>) map).containsKey(key);
    }

    /** A new map holding the entries of every map given, later ones over earlier, and nothing for any other value. */
    static Map<String, Object> merge(Object... sources) {
        Map<String, Object> merged = new LinkedHashMap<>();
        for (Object source : sources) {
            if (source instanceof Map) ((Map<?, ?>) source).forEach((key, item) -> merged.put(String.valueOf(key), item));
        }
        return merged;
    }

    static String string(Object value) {
        return value instanceof String ? (String) value : null;
    }

    /** A number's value as a double, as JavaScript holds every number. */
    static double number(Object value) {
        return ((Number) value).doubleValue();
    }

    static boolean isNumber(Object value) {
        return value instanceof Number;
    }

    static boolean isFiniteNumber(Object value) {
        return value instanceof Number && Double.isFinite(number(value));
    }

    static boolean isInteger(Object value) {
        if (!isFiniteNumber(value)) return false;
        double number = number(value);
        return Math.rint(number) == number;
    }

    static boolean isPrimitive(Object value) {
        return value == null || value instanceof String || value instanceof Boolean || isFiniteNumber(value);
    }

    /** A string's length in code points, as JSON Schema counts it, so an emoji counts one and a lone surrogate one. */
    static int codePointLength(String value) {
        return value.codePointCount(0, value.length());
    }

    /** Deep equality of JSON values: lists item by item, maps key by key in any order, numbers by value. */
    static boolean same(Object first, Object second) {
        if (first == second) return true;
        if (first == null || second == null) return false;
        if (first instanceof Number && second instanceof Number) return number(first) == number(second);
        if (first instanceof String && second instanceof String) return first.equals(second);
        if (first instanceof Boolean && second instanceof Boolean) return first.equals(second);
        if (first instanceof List && second instanceof List) {
            List<?> one = (List<?>) first;
            List<?> other = (List<?>) second;
            if (one.size() != other.size()) return false;
            for (int index = 0; index < one.size(); index++) {
                if (!same(one.get(index), other.get(index))) return false;
            }
            return true;
        }
        if (first instanceof Map && second instanceof Map) {
            Map<?, ?> one = (Map<?, ?>) first;
            Map<?, ?> other = (Map<?, ?>) second;
            if (one.size() != other.size()) return false;
            for (Map.Entry<?, ?> entry : one.entrySet()) {
                if (!other.containsKey(entry.getKey()) || !same(entry.getValue(), other.get(entry.getKey()))) return false;
            }
            return true;
        }
        return false;
    }

    /** The kind of a value, as an issue names what it received. */
    static String kindOf(Object value) {
        if (value == null) return "null";
        if (value instanceof List) return "array";
        if (value instanceof Map) return "object";
        if (value instanceof String) return "string";
        if (value instanceof Boolean) return "boolean";
        if (value instanceof Number) {
            double number = number(value);
            if (Double.isFinite(number)) return "number";
            return Double.isNaN(number) ? "NaN" : number > 0 ? "Infinity" : "-Infinity";
        }
        // A value JSON cannot hold, such as an Instant, is named by its class, as JavaScript names a Date.
        return value.getClass().getSimpleName().toLowerCase();
    }

    /** A value the rules answered with as a class of the application's, through Jackson. */
    static <T> T convert(Object value, Class<T> type) {
        return MAPPER.convertValue(value, type);
    }

    static <T> T convert(Object value, com.fasterxml.jackson.core.type.TypeReference<T> type) {
        return MAPPER.convertValue(value, type);
    }

    /**
     * A value as maps, lists and primitives, the same object when it already is
     * one. A Jackson {@code JsonNode}, an array or a collection is converted, and
     * any other object, such as a request record, through Jackson.
     */
    static Object plain(Object value) {
        if (isPlain(value, 0)) return value;
        try {
            return convert(value);
        } catch (StackOverflowError tooDeep) {
            throw new IllegalArgumentException("The value is nested too deeply to read", tooDeep);
        }
    }

    /** How deep a value may nest before it is no longer read, which a value that holds itself reaches. */
    private static final int MAX_DEPTH = 100_000;

    /** Whether a value is made of maps with text keys, lists and primitives. A deep one is walked without the stack. */
    private static boolean isPlain(Object value, int depth) {
        if (value == ConditionReader.ABSENT) return true;
        if (value == null || value instanceof String || value instanceof Boolean || value instanceof Number) return true;
        if (depth > 256) return isPlainDeep(value);
        if (value instanceof List) {
            for (Object item : (List<?>) value) if (!isPlain(item, depth + 1)) return false;
            return true;
        }
        if (value instanceof Map) {
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                if (!(entry.getKey() instanceof String) || !isPlain(entry.getValue(), depth + 1)) return false;
            }
            return true;
        }
        return false;
    }

    private static boolean isPlainDeep(Object root) {
        java.util.ArrayDeque<Object[]> pending = new java.util.ArrayDeque<>();
        pending.push(new Object[] {root, 0});
        while (!pending.isEmpty()) {
            Object[] next = pending.pop();
            Object value = next[0];
            int depth = (Integer) next[1];
            if (value == null || value instanceof String || value instanceof Boolean || value instanceof Number) continue;
            if (depth > MAX_DEPTH) return false;
            if (value instanceof List) {
                for (Object item : (List<?>) value) pending.push(new Object[] {item, depth + 1});
            } else if (value instanceof Map) {
                for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                    if (!(entry.getKey() instanceof String)) return false;
                    pending.push(new Object[] {entry.getValue(), depth + 1});
                }
            } else {
                return false;
            }
        }
        return true;
    }

    private static Object convert(Object value) {
        if (value == null || value instanceof String || value instanceof Boolean || value instanceof Number) return value;
        if (value instanceof JsonNode) return MAPPER.convertValue(value, Object.class);
        if (value instanceof Map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                String name = String.valueOf(entry.getKey());
                // Two keys that become the same text must not collide, one silently taking the other's place.
                if (copy.containsKey(name)) throw new IllegalArgumentException("Two keys of the value read as " + stringify(name));
                copy.put(name, convert(entry.getValue()));
            }
            return copy;
        }
        if (value instanceof Collection) {
            List<Object> copy = new ArrayList<>();
            for (Object item : (Collection<?>) value) copy.add(convert(item));
            return copy;
        }
        if (value.getClass().isArray()) {
            List<Object> copy = new ArrayList<>();
            for (int index = 0; index < Array.getLength(value); index++) copy.add(convert(Array.get(value, index)));
            return copy;
        }
        try {
            return MAPPER.convertValue(value, Object.class);
        } catch (IllegalArgumentException unconvertible) {
            // Kept as it is, so an issue names its kind.
            return value;
        }
    }

    /** A number as JavaScript writes it: {@code 2} for 2.0, {@code 0.0001}, {@code 1e+21}. */
    static String numberText(Number value) {
        double number = value.doubleValue();
        if (Double.isNaN(number)) return "NaN";
        if (Double.isInfinite(number)) return number > 0 ? "Infinity" : "-Infinity";
        if (number == 0) return "0";
        double magnitude = Math.abs(number);
        // A whole number a long holds exactly is its digits.
        if (magnitude < 9007199254740992.0 && number == Math.rint(number)) return Long.toString((long) number);
        if (magnitude >= 1e21 || magnitude < 1e-6) {
            String text = Double.toString(number);
            int exponent = text.indexOf('E');
            String mantissa = text.substring(0, exponent);
            if (mantissa.endsWith(".0")) mantissa = mantissa.substring(0, mantissa.length() - 2);
            String power = text.substring(exponent + 1);
            return mantissa + "e" + (power.startsWith("-") ? power : "+" + power);
        }
        return new BigDecimal(Double.toString(number)).stripTrailingZeros().toPlainString();
    }

    /** JSON text as JavaScript's {@code JSON.stringify} writes it, for messages. */
    static String stringify(Object value) {
        StringBuilder out = new StringBuilder();
        write(out, value);
        return out.toString();
    }

    private static void write(StringBuilder out, Object value) {
        if (value == null) {
            out.append("null");
        } else if (value instanceof String) {
            writeString(out, (String) value);
        } else if (value instanceof Number) {
            double number = ((Number) value).doubleValue();
            out.append(Double.isFinite(number) ? numberText((Number) value) : "null");
        } else if (value instanceof Boolean) {
            out.append(value);
        } else if (value instanceof List) {
            out.append('[');
            Iterator<?> items = ((List<?>) value).iterator();
            while (items.hasNext()) {
                write(out, items.next());
                if (items.hasNext()) out.append(',');
            }
            out.append(']');
        } else if (value instanceof Map) {
            out.append('{');
            Iterator<? extends Map.Entry<?, ?>> entries = ((Map<?, ?>) value).entrySet().iterator();
            while (entries.hasNext()) {
                Map.Entry<?, ?> entry = entries.next();
                writeString(out, String.valueOf(entry.getKey()));
                out.append(':');
                write(out, entry.getValue());
                if (entries.hasNext()) out.append(',');
            }
            out.append('}');
        } else {
            writeString(out, String.valueOf(value));
        }
    }

    private static void writeString(StringBuilder out, String text) {
        out.append('"');
        for (int index = 0; index < text.length(); index++) {
            char character = text.charAt(index);
            switch (character) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                case '\b': out.append("\\b"); break;
                case '\f': out.append("\\f"); break;
                default:
                    if (character < 0x20) out.append(String.format("\\u%04x", (int) character));
                    else out.append(character);
            }
        }
        out.append('"');
    }
}

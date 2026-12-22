package com.featurevisor.schemas;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Field paths as form libraries write them: {@code address.city}, {@code items.0.name}, {@code items[].name}, {@code labels.*}. */
final class Paths {
    /** Reads a key quoted in brackets as JSON reads text. */
    private static final ObjectMapper JSON = new ObjectMapper();

    private Paths() {}

    enum Kind { KEY, INDEX, ITEMS, VALUES }

    /** One step of a field path: an object key, an array index, every item, or every value of an open object. */
    static final class Step {
        final Kind kind;
        final String key;
        final int index;

        private Step(Kind kind, String key, int index) {
            this.kind = kind;
            this.key = key;
            this.index = index;
        }

        static Step key(String key) { return new Step(Kind.KEY, key, -1); }
        static Step index(int index) { return new Step(Kind.INDEX, null, index); }
        static final Step ITEMS = new Step(Kind.ITEMS, null, -1);
        static final Step VALUES = new Step(Kind.VALUES, null, -1);

        /** The step as a path part: its key, its index, {@code []} or {@code *}. */
        Object part() {
            switch (kind) {
                case KEY: return key;
                case INDEX: return index;
                case ITEMS: return "[]";
                default: return "*";
            }
        }
    }

    /** The paths read so far, which a form names over and over, so a few thousand names a request makes cannot fill memory. */
    private static final int MAX_PARSED = 1024;
    /** The longest path, in characters, that is kept. */
    static final int MAX_KEPT_LENGTH = 256;

    /**
     * The most steps of a path a form name or a field can place a value by, twice what a value can nest
     * through references, so a name a request makes up never runs the stack out.
     */
    static final int MAX_PATH_STEPS = 256;
    private static final java.util.concurrent.ConcurrentHashMap<String, List<Step>> PARSED = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * A number after a dot or in brackets is an index, so {@code items.0} and {@code items[0]} are the same.
     * The steps are the same list each time for a path, and cannot be changed.
     */
    static List<Step> parse(String path) {
        if (path == null || path.isEmpty()) return List.of();
        // A path a request names can be of any length, so only short ones, which forms are made of, are kept.
        if (path.length() > MAX_KEPT_LENGTH) return java.util.Collections.unmodifiableList(read(path));
        List<Step> steps = PARSED.get(path);
        if (steps == null) {
            steps = java.util.Collections.unmodifiableList(read(path));
            if (PARSED.size() >= MAX_PARSED) PARSED.clear();
            PARSED.put(path, steps);
        }
        return steps;
    }

    private static List<Step> read(String path) {
        List<Step> steps = new ArrayList<>();
        int index = 0;
        StringBuilder key = new StringBuilder();
        while (index < path.length()) {
            char character = path.charAt(index);
            if (character == '.') {
                flush(key, steps);
                index++;
            } else if (character == '[') {
                flush(key, steps);
                if (index + 1 < path.length() && (path.charAt(index + 1) == '"' || path.charAt(index + 1) == '\'')) {
                    Object[] quoted = readQuoted(path, index + 1);
                    if (quoted != null) {
                        steps.add(Step.key((String) quoted[0]));
                        index = (Integer) quoted[1] + 1;
                        continue;
                    }
                }
                int end = path.indexOf(']', index);
                String inside = end == -1 ? path.substring(index + 1) : path.substring(index + 1, end);
                if (inside.isEmpty()) steps.add(Step.ITEMS);
                else steps.add(stepOf(inside, inside.replaceAll("^[\"']|[\"']$", "")));
                index = end == -1 ? path.length() : end + 1;
            } else {
                key.append(character);
                index++;
            }
        }
        flush(key, steps);
        return steps;
    }

    /** A step from its text: {@code *}, an index, or a key, which is {@code key} when quotes were taken off it. */
    private static Step stepOf(String text, String key) {
        if (text.equals("*")) return Step.VALUES;
        return isIndex(text) ? Step.index(Integer.parseInt(text)) : Step.key(key);
    }

    static boolean isIndex(String text) {
        int length = text.length();
        if (length == 0 || length >= 10 || (text.charAt(0) == '0' && length > 1)) return false;
        for (int at = 0; at < length; at++) if (text.charAt(at) < '0' || text.charAt(at) > '9') return false;
        return true;
    }

    private static void flush(StringBuilder key, List<Step> steps) {
        if (key.length() == 0) return;
        String text = key.toString();
        steps.add(stepOf(text, text));
        key.setLength(0);
    }

    /** Whether a key is written by a dot in a path, and not quoted: it holds no dot or bracket, is not empty, {@code *} or an index. */
    static boolean readsAsKey(String key) {
        return !key.isEmpty() && !key.equals("*") && !isIndex(key) && key.indexOf('.') < 0 && key.indexOf('[') < 0 && key.indexOf(']') < 0;
    }

    /** A path with a key after it: by a dot, or quoted in brackets as JSON quotes text where a path would read the key otherwise. */
    static String joinKey(String at, String key) {
        if (!readsAsKey(key)) return at + "[" + Json.stringify(key) + "]";
        return at.isEmpty() ? key : at + "." + key;
    }

    /** Two paths as one, the second written from where the first ends, which may start with a bracket. */
    static String joinPaths(String at, String path) {
        if (at.isEmpty() || path.isEmpty()) return at + path;
        return path.charAt(0) == '[' ? at + path : at + "." + path;
    }

    /** A path of keys with dots, as conditions write the fields they read, put after a node's path, a key quoted where a path would read it otherwise. */
    static String joinDots(String at, String path) {
        if (path.isEmpty()) return at;
        String joined = at;
        for (String key : path.split("\\.", -1)) joined = joinKey(joined, key);
        return joined;
    }

    /**
     * A path as a field name with dots, such as {@code items.0.name}, the names forms give their inputs: indexes
     * by dots, and keys quoted in brackets where a path would read them otherwise.
     */
    static String format(List<?> path) {
        if (path.size() == 1 && path.get(0) instanceof String && readsAsKey((String) path.get(0))) return (String) path.get(0);
        String text = "";
        for (Object part : path) {
            if (part instanceof Number) text = text.isEmpty() ? String.valueOf(part) : text + "." + part;
            else text = joinKey(text, String.valueOf(part));
        }
        return text;
    }

    /**
     * A handle's path, the one writer of paths: keys by dots, each quoted in brackets where a path would read it
     * otherwise, such as {@code labels["member.joined"]}, indexes by dots, {@code []} for every item and
     * {@code *} for every value.
     */
    static String formatSteps(List<Step> steps) {
        String text = "";
        for (Step step : steps) {
            if (step.kind == Kind.KEY) text = joinKey(text, step.key);
            else if (step.kind == Kind.INDEX) text = text.isEmpty() ? String.valueOf(step.index) : text + "." + step.index;
            else if (step.kind == Kind.ITEMS) text += "[]";
            else text = text.isEmpty() ? "*" : text + ".*";
        }
        return text;
    }

    /**
     * The text of a key quoted in brackets, from the quote at {@code start}, and where the bracket after it closes,
     * or null where no bracket follows the closing quote. A backslash escapes the next character, and double quotes
     * read as JSON reads them.
     */
    private static Object[] readQuoted(String path, int start) {
        char quote = path.charAt(start);
        for (int index = start + 1; index < path.length(); index++) {
            char each = path.charAt(index);
            if (each == '\\') {
                index++;
                continue;
            }
            if (each != quote) continue;
            if (index + 1 >= path.length() || path.charAt(index + 1) != ']') return null;
            String inside = path.substring(start + 1, index);
            String key = inside.replaceAll("\\\\(.)", "$1");
            if (quote == '"') {
                try {
                    key = JSON.readValue("\"" + inside + "\"", String.class);
                } catch (Exception unknown) {
                    // An escape JSON does not know stands for the character after it.
                }
            }
            return new Object[] {key, index + 1};
        }
        return null;
    }

    /** The message path of a field: keys, {@code []} for items and {@code *} for an open object's values. */
    static List<String> messagePath(String field) {
        List<String> mpath = new ArrayList<>();
        for (Step step : parse(field)) {
            mpath.add(step.kind == Kind.KEY ? step.key : step.kind == Kind.VALUES ? "*" : "[]");
        }
        return mpath;
    }

    /** Whether {@code inner} is {@code outer} or a path inside it. */
    static boolean isAtOrInside(List<Object> inner, List<Object> outer) {
        if (inner.size() < outer.size()) return false;
        for (int index = 0; index < outer.size(); index++) {
            if (!String.valueOf(inner.get(index)).equals(String.valueOf(outer.get(index)))) return false;
        }
        return true;
    }

    /**
     * Paths by their steps, which says whether any of them sits at or inside a place without looking at
     * each, since a long list can have as many issues as it has places to ask about.
     */
    static final class PathTree {
        private final Map<String, PathTree> inside = new HashMap<>();
        private boolean reached;

        void add(List<Object> path) {
            PathTree part = this;
            part.reached = true;
            for (Object step : path) {
                part = part.inside.computeIfAbsent(String.valueOf(step), key -> new PathTree());
                part.reached = true;
            }
        }

        /** Whether a path added is {@code path}, or one inside it. */
        boolean reaches(List<Object> path) {
            PathTree part = this;
            for (int index = 0; part != null && index < path.size(); index++) part = part.inside.get(String.valueOf(path.get(index)));
            return part != null && part.reached;
        }
    }

    /** Whether a concrete path matches a path with {@code []} and {@code *} steps, at or inside it. */
    static boolean matchesSteps(List<Object> path, List<Step> steps) {
        if (path.size() < steps.size()) return false;
        for (int index = 0; index < steps.size(); index++) {
            Step step = steps.get(index);
            String part = String.valueOf(path.get(index));
            if (step.kind == Kind.INDEX && !part.equals(String.valueOf(step.index))) return false;
            if (step.kind == Kind.KEY && !part.equals(step.key)) return false;
        }
        return true;
    }

    /** The steps of a concrete path, for finding the field it names in a schema. */
    static List<Step> stepsOf(List<Object> path) {
        List<Step> steps = new ArrayList<>();
        for (Object part : path) steps.add(part instanceof Integer ? Step.index((Integer) part) : Step.key(String.valueOf(part)));
        return steps;
    }
}

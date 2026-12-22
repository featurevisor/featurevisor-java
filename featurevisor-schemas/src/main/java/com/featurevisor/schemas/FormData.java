package com.featurevisor.schemas;

import com.featurevisor.sdk.ConditionReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Reads the names and texts a form posts by a schema's types: names such as {@code address.city} or
 * {@code items[0].name} nest, a name given several times fills a list field, an empty text is absent,
 * or {@code null} for a nullable field, numbers and booleans are read from their text, and names the
 * schema does not describe are left out.
 */
final class FormData {
    private FormData() {}

    /** The most steps a name may have. */
    private static final int MAX_STEPS = Paths.MAX_PATH_STEPS;

    private static final Pattern NUMBER = Pattern.compile("[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?");
    /** The largest whole number a double holds exactly. */
    private static final double SAFE = 9007199254740991.0;

    /** The names no form may write, which would reach what an object holds beside its fields in some runtimes. */
    private static final List<String> UNSAFE_KEYS = List.of("__proto__", "prototype", "constructor");

    /** A list's rows while a form is read: those named by an index, in index order, then those added. */
    private static final class Rows {
        final java.util.TreeMap<Integer, Object> byIndex = new java.util.TreeMap<>();
        final List<Object> added = new ArrayList<>();
    }

    /** The one kind every listed value has, so {@code enum: [1, 2]} reads as a number, or null. */
    private static String listedType(List<?> values) {
        String kind = null;
        for (Object value : values) {
            if (value == null) continue;
            String each = value instanceof Number ? "number" : value instanceof Boolean ? "boolean" : "other";
            if (kind != null && !kind.equals(each)) return null;
            kind = each;
        }
        return "number".equals(kind) || "boolean".equals(kind) ? kind : null;
    }

    /** The kind several branches' texts are read as: the one kind they all have, or null where they differ. */
    private static String agreedKind(List<String> kinds) {
        String first = kinds.get(0);
        boolean same = true;
        boolean numbers = true;
        for (String kind : kinds) {
            same = same && java.util.Objects.equals(kind, first);
            numbers = numbers && ("integer".equals(kind) || "number".equals(kind));
        }
        if (same) return "object".equals(first) || "array".equals(first) ? null : first;
        return numbers ? "number" : null;
    }

    /**
     * The kind of value a field's text fills. A nullable field's is its other branch's, and that of a
     * {@code oneOf} of several, such as choices written as constants, is the kind they all have.
     */
    private static String fieldType(Object node, Resolver resolve) {
        return fieldType(node, resolve, new ArrayList<>());
    }

    /** {@code seen} holds the nodes on the way, so a schema that comes back to itself stops. */
    private static String fieldType(Object node, Resolver resolve, List<Object> seen) {
        Map<String, Object> resolved = Engine.resolveNode(node, resolve);
        if (resolved == null) return null;
        for (Object each : seen) if (each == resolved) return null;
        if (resolved.get("type") instanceof String) return (String) resolved.get("type");
        if (resolved.get("enum") instanceof List) return listedType((List<?>) resolved.get("enum"));
        if (resolved.containsKey("const")) return listedType(java.util.Collections.singletonList(resolved.get("const")));
        if (!(resolved.get("oneOf") instanceof List)) return null;
        List<Object> inside = new ArrayList<>(seen);
        inside.add(resolved);
        List<String> kinds = new ArrayList<>();
        for (Object branch : (List<?>) resolved.get("oneOf")) {
            Map<String, Object> each = Engine.resolveNode(branch, resolve);
            if (each == null || (each.containsKey("const") && each.get("const") == null)) continue;
            kinds.add(fieldType(each, resolve, inside));
        }
        if (kinds.isEmpty()) return null;
        return kinds.size() == 1 ? kinds.get(0) : agreedKind(kinds);
    }

    /** Text from a form, read by the type it fills. */
    private static Object readText(String raw, String type) {
        if ("integer".equals(type) || "number".equals(type)) {
            String trimmed = Reading.trim(raw);
            // An integer is a sign and digits, so 1e3 and 55.000 stay text, and a number may have a point and an exponent.
            if ("integer".equals(type) ? !isDigits(trimmed) : !isDigits(trimmed) && !NUMBER.matcher(trimmed).matches()) return raw;
            double number = Double.parseDouble(trimmed);
            // One a number cannot hold stays the text it was, which its rules refuse, rather than another number.
            boolean whole = number == Math.rint(number) && !Double.isInfinite(number);
            boolean held = "integer".equals(type) && whole ? Math.abs(number) <= SAFE : !Double.isInfinite(number);
            if (!held) return raw;
            return whole && Math.abs(number) <= SAFE ? (Object) (long) number : (Object) number;
        }
        if ("boolean".equals(type)) {
            if (raw.equals("on") || raw.equals("true")) return true;
            if (raw.equals("false")) return false;
        }
        return raw;
    }

    /** Whether text is only digits, with a sign or without, which needs no pattern to read as a number. */
    private static boolean isDigits(String text) {
        int start = !text.isEmpty() && (text.charAt(0) == '-' || text.charAt(0) == '+') ? 1 : 0;
        if (text.length() == start) return false;
        for (int at = start; at < text.length(); at++) if (text.charAt(at) < '0' || text.charAt(at) > '9') return false;
        return true;
    }

    private static boolean isHolder(Object value) {
        return value instanceof Rows || value instanceof Map;
    }

    /**
     * Sets a value at a path, making the objects and lists on the way. With {@code keep}, an existing value
     * stays. A path whose steps do not fit what is there, such as an index into an object, sets nothing.
     */
    @SuppressWarnings("unchecked")
    private static void setAt(Map<String, Object> root, List<Paths.Step> steps, Object value, boolean keep) {
        Object holder = root;
        for (int index = 0; index < steps.size(); index++) {
            Paths.Step step = steps.get(index);
            boolean last = index == steps.size() - 1;
            Paths.Step next = last ? null : steps.get(index + 1);
            boolean list = next != null && (next.kind == Paths.Kind.INDEX || next.kind == Paths.Kind.ITEMS);
            if (holder instanceof Rows) {
                Rows rows = (Rows) holder;
                if (step.kind == Paths.Kind.ITEMS) {
                    Object made = last ? value : list ? new Rows() : new LinkedHashMap<String, Object>();
                    rows.added.add(made);
                    if (last) return;
                    holder = made;
                    continue;
                }
                if (step.kind != Paths.Kind.INDEX) return;
                Object existing = rows.byIndex.get(step.index);
                if (last) {
                    if (!keep || existing == null && !rows.byIndex.containsKey(step.index)) rows.byIndex.put(step.index, value);
                    return;
                }
                Object child = isHolder(existing) ? existing : list ? new Rows() : new LinkedHashMap<String, Object>();
                rows.byIndex.put(step.index, child);
                holder = child;
                continue;
            }
            Map<String, Object> object = (Map<String, Object>) holder;
            if (step.kind != Paths.Kind.KEY && step.kind != Paths.Kind.VALUES) return;
            String name = step.kind == Paths.Kind.VALUES ? "*" : step.key;
            Object existing = object.get(name);
            if (last) {
                if (!keep || existing == null && !object.containsKey(name)) object.put(name, value);
                return;
            }
            Object child = isHolder(existing) ? existing : list ? new Rows() : new LinkedHashMap<String, Object>();
            object.put(name, child);
            holder = child;
        }
    }

    /** A value as it was read, with each list's rows numbered from 0 in index order, then those added. */
    @SuppressWarnings("unchecked")
    private static Object finish(Object value) {
        if (value instanceof Rows) {
            List<Object> rows = new ArrayList<>();
            for (Object row : ((Rows) value).byIndex.values()) rows.add(finish(row));
            for (Object row : ((Rows) value).added) rows.add(finish(row));
            return rows;
        }
        if (value instanceof Map) {
            Map<String, Object> object = (Map<String, Object>) value;
            for (Map.Entry<String, Object> entry : object.entrySet()) entry.setValue(finish(entry.getValue()));
        }
        return value;
    }

    /** Keeps the row of objects an empty input sits in, so a row whose inputs were all empty is still posted. */
    private static void keepRow(Map<String, Object> root, List<Paths.Step> steps, java.util.function.Function<List<Paths.Step>, Store.Location> find,
            Resolver resolve) {
        for (int end = steps.size() - 1; end >= 0; end--) {
            if (steps.get(end).kind != Paths.Kind.INDEX) continue;
            List<Paths.Step> row = steps.subList(0, end + 1);
            Store.Location located = find.apply(row);
            Map<String, Object> rules = located == null ? null : Engine.resolveNode(located.node, resolve);
            // A row that can be null is the object of its other branch.
            if (rules != null && Derived.isObjectNode(Derived.nonNullBranch(rules, resolve))) {
                setAt(root, row, new LinkedHashMap<String, Object>(), true);
                return;
            }
        }
    }

    /** Where each row a reading kept sits once its list is numbered from 0, by the index it was posted under, so the next reading finds each row's value. */
    static final class Places {
        Map<String, Places> keys;
        /** The place of each row, by the index it was posted under. */
        Map<Integer, Integer> place;
        Map<Integer, Places> at;
    }

    /** The places of a reading's rows, before its lists are numbered from 0. */
    private static Places placesOf(Object value) {
        if (value instanceof Rows) {
            Places places = new Places();
            places.place = new java.util.HashMap<>();
            places.at = new java.util.HashMap<>();
            for (Map.Entry<Integer, Object> row : ((Rows) value).byIndex.entrySet()) {
                places.place.put(row.getKey(), places.place.size());
                Places inner = placesOf(row.getValue());
                if (inner != null) places.at.put(row.getKey(), inner);
            }
            return places;
        }
        if (!(value instanceof Map)) return null;
        Places places = null;
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
            Places inner = placesOf(entry.getValue());
            if (inner == null) continue;
            if (places == null) {
                places = new Places();
                places.keys = new java.util.HashMap<>();
            }
            places.keys.put(String.valueOf(entry.getKey()), inner);
        }
        return places;
    }

    /**
     * A name's steps with each index as the place its row has in the last reading, whose rows are numbered from 0,
     * so the row's value is found. A row the last reading did not keep has no value, and reads as any row does.
     */
    private static List<Paths.Step> placedSteps(List<Paths.Step> steps, Places places) {
        Places at = places;
        List<Paths.Step> placed = new ArrayList<>();
        for (Paths.Step step : steps) {
            if (step.kind == Paths.Kind.KEY) {
                at = at != null && at.keys != null ? at.keys.get(step.key) : null;
                placed.add(step);
                continue;
            }
            if (step.kind != Paths.Kind.INDEX) {
                at = null;
                placed.add(step);
                continue;
            }
            boolean rows = at != null && at.place != null;
            int position = rows ? at.place.getOrDefault(step.index, -1) : -1;
            at = rows ? at.at.get(step.index) : null;
            if (position == -1) placed.add(Paths.Step.ITEMS);
            else placed.add(position == step.index ? step : Paths.Step.index(position));
        }
        return placed;
    }

    /** What a reading gives: the value, and where its rows sit, for reading again. */
    static final class FormReading {
        final Object value;
        final Places rows;

        FormReading(Object value, Places rows) {
            this.value = value;
            this.rows = rows;
        }
    }

    private static boolean contains(List<Object> above, Object self) {
        for (Object each : above) if (each == self || (self instanceof String && self.equals(each))) return true;
        return false;
    }

    /**
     * The rules a node has for a value: with the mutations that match it applied, through references, the variant
     * the value chooses and a nullable one's other branch, as validating walks them.
     */
    private static Map<String, Object> rulesFor(Object node, Object value, Resolver resolve, Views.Adjust adjust) {
        Object current = adjust.apply(node, value);
        for (int depth = 0; depth <= Engine.MAX_REFERENCE_DEPTH; depth++) {
            Map<String, Object> map = Json.map(current);
            if (map == null) return null;
            Object next;
            if (map.get("schema") instanceof String) next = Engine.referenceOf(map, resolve);
            else {
                next = Variants.variantFor(map, value, resolve);
                if (next == null) next = Derived.nullableOf(map, resolve, value);
            }
            if (next == null) return map;
            current = adjust.apply(next, value);
        }
        return null;
    }

    /**
     * Settles a value read from a form by its schema. An unchecked box reads as {@code false}, and a required list
     * with nothing chosen as {@code []}, since neither sends anything. That holds at every depth, so a required
     * object nothing was sent for holds them too, unless it is one of the objects around it, as in a schema that
     * references itself. An optional object nothing was sent for stays absent, whatever it requires, as a form that
     * never touched it leaves it. {@code above} names those objects: a schema by its hash, which a view's copies
     * keep, and any other object by itself.
     */
    @SuppressWarnings("unchecked")
    private static Object settle(Object node, Object value, Resolver resolve, Views.Adjust adjust, List<Object> above, boolean absent) {
        Map<String, Object> rules = rulesFor(node, value, resolve, adjust);
        if (value instanceof List) {
            Object items = rules != null && "array".equals(rules.get("type")) ? rules.get("items") : null;
            List<Object> list = new ArrayList<>();
            for (Object item : (List<?>) value) list.add(settle(items, item, resolve, adjust, above, false));
            return list;
        }
        Object self = rules == null ? null : rules.get("hash") != null ? rules.get("hash") : rules;
        if (!(value instanceof Map) || rules == null || (absent && contains(above, self))) return value;
        List<Object> inside = new ArrayList<>(above);
        inside.add(self);
        Map<String, Object> object = (Map<String, Object>) value;
        Map<String, Object> properties = Json.map(rules.get("properties")) != null ? Json.map(rules.get("properties")) : new LinkedHashMap<>();
        List<?> required = rules.get("required") instanceof List ? (List<?>) rules.get("required") : List.of();
        for (String key : new ArrayList<>(object.keySet())) {
            Object child = properties.containsKey(key) ? properties.get(key) : rules.get("additionalProperties");
            object.put(key, settle(child, object.get(key), resolve, adjust, inside, false));
        }
        for (Map.Entry<String, Object> property : properties.entrySet()) {
            String key = property.getKey();
            if (object.containsKey(key)) continue;
            String type = fieldType(property.getValue(), resolve);
            // Only a box reads unticked as false. A yes or no question nobody answered is missing.
            if (Derived.renderAs(property.getValue(), resolve) == RenderAs.BOOLEAN) object.put(key, false);
            else if ("array".equals(type) && required.contains(key)) object.put(key, new ArrayList<>());
            else if ("object".equals(type) && required.contains(key)) {
                Map<String, Object> filled = (Map<String, Object>) settle(property.getValue(), new LinkedHashMap<String, Object>(), resolve, adjust, inside, true);
                if (!filled.isEmpty()) object.put(key, filled);
            }
        }
        return value;
    }

    /**
     * Reads the names and texts of a form by a schema's types. A name with an index no smaller than
     * the number of entries is left out, and so is one that would leave the lists more gaps than that
     * number, since no form sends either.
     */
    static List<String[]> entries(Map<String, ?> data) {
        List<String[]> entries = new ArrayList<>();
        for (Map.Entry<String, ?> entry : data.entrySet()) {
            Object texts = entry.getValue();
            if (texts == null) continue;
            if (texts instanceof Iterable) {
                for (Object text : (Iterable<?>) texts) entries.add(new String[] {entry.getKey(), text == null ? "" : text.toString()});
            } else if (texts instanceof Object[]) {
                for (Object text : (Object[]) texts) entries.add(new String[] {entry.getKey(), text == null ? "" : text.toString()});
            } else {
                entries.add(new String[] {entry.getKey(), texts.toString()});
            }
        }
        return entries;
    }

    /** An ordered list of pairs, each a map entry, an array or a list of a name and a text. */
    static List<String[]> entries(List<?> pairs) {
        List<String[]> entries = new ArrayList<>();
        for (Object pair : pairs) {
            Object name;
            Object text;
            if (pair instanceof Map.Entry) {
                name = ((Map.Entry<?, ?>) pair).getKey();
                text = ((Map.Entry<?, ?>) pair).getValue();
            } else if (pair instanceof Object[] && ((Object[]) pair).length == 2) {
                name = ((Object[]) pair)[0];
                text = ((Object[]) pair)[1];
            } else if (pair instanceof List && ((List<?>) pair).size() == 2) {
                name = ((List<?>) pair).get(0);
                text = ((List<?>) pair).get(1);
            } else {
                throw new IllegalArgumentException("Form data pairs must be Map.Entry values or two item arrays or lists, not " + pair);
            }
            if (!(name instanceof String)) throw new IllegalArgumentException("A form data name must be text, not " + name);
            entries.add(new String[] {(String) name, text == null ? "" : text.toString()});
        }
        return entries;
    }

    /** A raw {@code application/x-www-form-urlencoded} body, read in the order it was posted. */
    static List<String[]> entries(String body) {
        List<String[]> entries = new ArrayList<>();
        if (body != null) {
            for (String pair : body.split("&")) {
                if (pair.isEmpty()) continue;
                int equals = pair.indexOf('=');
                entries.add(equals < 0 ? new String[] {decode(pair), ""} : new String[] {decode(pair.substring(0, equals)), decode(pair.substring(equals + 1))});
            }
        }
        return entries;
    }

    /** Percent decoding as a browser's {@code URLSearchParams} does: {@code +} is a space, and a bad escape stays as written. */
    private static String decode(String text) {
        if (text.indexOf('%') < 0 && text.indexOf('+') < 0) return text;
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream(text.length());
        for (int index = 0; index < text.length(); index++) {
            char each = text.charAt(index);
            if (each == '+') bytes.write(' ');
            else if (each == '%' && index + 2 < text.length() && hex(text.charAt(index + 1)) >= 0 && hex(text.charAt(index + 2)) >= 0) {
                bytes.write(hex(text.charAt(index + 1)) * 16 + hex(text.charAt(index + 2)));
                index += 2;
            } else {
                byte[] utf8 = String.valueOf(each).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                // A surrogate pair is written whole.
                if (Character.isHighSurrogate(each) && index + 1 < text.length()) {
                    utf8 = text.substring(index, index + 2).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    index++;
                }
                bytes.write(utf8, 0, utf8.length);
            }
        }
        return new String(bytes.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
    }

    private static int hex(char each) {
        return Character.digit(each, 16);
    }

    /** How many dots and brackets a name has, which is one fewer than its steps at the least. */
    private static int separators(String name) {
        int count = 0;
        for (int at = 0; at < name.length(); at++) if (name.charAt(at) == '.' || name.charAt(at) == '[') count++;
        return count;
    }

    static FormReading readEntries(Object node, List<String[]> entries, Resolver resolve, Object last, Views.Adjust adjust,
            Places rows, Keywords.Reader read) {
        Map<String, Object> result = new LinkedHashMap<>();
        // Each name is found as validating walks to it: every row and open value under the mutations its own value
        // brings, and a variant's field by the variant the value chooses.
        Store.Walk walk = new Store.Walk(last, 0, adjust);
        java.util.function.Function<List<Paths.Step>, Store.Location> find = steps -> {
            Store.Location found = Store.locate(resolve, node, placedSteps(steps, rows), List.of(), List.of(), walk);
            if (found == null || read == null || !(found.node instanceof Map) || Keywords.readKeywords(Json.map(found.node)).isEmpty()) return found;
            return new Store.Location(Keywords.describeKeywords(Json.map(found.node), read, found.around), found.mpath, found.scopes, found.value,
                found.required, found.dependentOn, found.around, found.excluded, found.open);
        };

        for (String[] entry : entries) {
            String raw = entry[1];
            // A name with more steps than any form has is left out before it is parsed, so a long one costs nothing to keep.
            if (entry[0].length() > Paths.MAX_KEPT_LENGTH && separators(entry[0]) >= MAX_STEPS) continue;
            List<Paths.Step> steps = Paths.parse(entry[0]);
            // A name that goes deeper than any schema nests is not one a form sends, and none reaches a prototype.
            if (steps.isEmpty() || steps.size() > MAX_STEPS) continue;
            boolean unsafe = false;
            for (Paths.Step step : steps) unsafe = unsafe || (step.kind == Paths.Kind.KEY && UNSAFE_KEYS.contains(step.key));
            if (unsafe) continue;

            Store.Location field = find.apply(steps);
            if (field == null) continue;

            if (raw.isEmpty()) {
                Paths.Step lastStep = steps.get(steps.size() - 1);
                // Clearing a nullable field is how a form sets it to null.
                if (Derived.takesNull(field.node, resolve, new Seen()) && !"array".equals(fieldType(field.node, resolve))) {
                    setAt(result, steps, null, false);
                } else if (lastStep.kind == Paths.Kind.INDEX && !Derived.isObjectNode(Engine.resolveNode(field.node, resolve))) {
                    // A list's item is a value, so an empty one keeps its place.
                    setAt(result, steps, "", false);
                } else {
                    keepRow(result, steps, find, resolve);
                }
                continue;
            }

            String type = fieldType(field.node, resolve);
            // A name given several times, or written `tags[]`, fills a list field.
            if ("array".equals(type) && steps.get(steps.size() - 1).kind != Paths.Kind.ITEMS) {
                steps = new ArrayList<>(steps);
                steps.add(Paths.Step.ITEMS);
                field = find.apply(steps);
                if (field == null) continue;
                type = fieldType(field.node, resolve);
            }

            setAt(result, steps, readText(raw, type), false);
        }

        Places places = placesOf(result);
        return new FormReading(settle(node, finish(result), resolve, adjust, new ArrayList<>(), false), places);
    }
}

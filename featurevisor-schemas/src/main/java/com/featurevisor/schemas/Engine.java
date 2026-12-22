package com.featurevisor.schemas;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.featurevisor.sdk.ConditionReader;
import com.featurevisor.sdk.VariableMutations;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/** Compiles schema nodes, as the datafile holds them, into validators: the port of the JavaScript package's engine. */
final class Engine {
    private Engine() {}

    private static final ObjectMapper JSON = new ObjectMapper();

    /** Issues after which an object's {@code issues} could not trust the values they compare. */
    private static final Set<String> SHAPE_CODES = new HashSet<>(Arrays.asList(
        "type", "required", "enum", "const", "additionalProperties", "oneOf", "schemaNotFound",
        // The operators that read timestamps and versions cannot compare a value that is neither.
        "format"));

    static void report(Run run, Position at, String code, Map<String, Object> params) {
        report(run, at, code, params, null);
    }

    /** Reports an issue at a position, with the message a check in code brings, which wins over every other. */
    static void report(Run run, Position at, String code, Map<String, Object> params, String ownMessage) {
        run.failed = true;
        if (SHAPE_CODES.contains(code)) run.shape(at.path());
        if (run.trial) return;
        if (run.entries != null) {
            if (code.equals("refine")) run.entries.add(at.path());
            return;
        }
        // The field's title, so a message can say `{title} is required`.
        // The params are this issue's own, so the title goes in them.
        String title = at.title != null ? at.title : at.listTitle;
        if (title != null) params.put("title", title);
        // An open object's value's key, so a message can name which, never over a key of the issue's own.
        if (at.valueKey != null && !params.containsKey("key")) params.put("key", at.valueKey);
        String message = Messages.choose(code, params, at, run.sources(), ownMessage);
        run.issues.add(new SchemaIssue(message, new ArrayList<>(at.path()), code, params, run.schema, null));
    }

    /**
     * Hands each issue from an index on to the instance's message translator, the last step of
     * its wording, once mutations have named their issues, so a translator sees {@code mutation}.
     */
    static void translate(Run run, int from) {
        if (run.translate == null) return;
        for (int index = from; index < run.issues.size(); index++) {
            SchemaIssue issue = run.issues.get(index);
            String translated = run.translate.translate(issue, run.sources().info);
            if (translated != null) run.issues.set(index, issue.withMessage(translated));
        }
    }

    /** Where a missing field's issue sits: at the field, worded by the messages for that field, with its title. */
    static Position missingField(List<Object> path, List<String> mpath, List<Messages.Scope> scopes, Object field,
            Resolver resolve) {
        List<Messages.Scope> all = new ArrayList<>(scopes);
        ownScopes(field, mpath.size(), resolve, all);
        return new Position(path, mpath, all, titleOf(field, resolve));
    }

    /** The same for a key of the object at a position, whose lists are built from it. */
    static Position missingField(Position object, String key, Object field, Resolver resolve) {
        List<Messages.Scope> all = new ArrayList<>(object.scopes);
        ownScopes(field, object.mpathLength() + 1, resolve, all);
        return object.child(key, key, all, titleOf(field, resolve));
    }

    static Map<String, Object> params(Object... pairs) {
        Map<String, Object> params = new LinkedHashMap<>(8);
        for (int index = 0; index < pairs.length; index += 2) params.put((String) pairs[index], pairs[index + 1]);
        return params;
    }

    /** The params of a missing key's issue, naming the key that asks for it when another does. */
    static Map<String, Object> missingParams(String key, String dependentOn) {
        return dependentOn == null ? params("key", key) : params("key", key, "dependentOn", dependentOn);
    }

    // References

    /** Where a reference keeps what mutations of the nodes around it change for this use of the schema. */
    static final String OVERRIDES = "\u0000overrides";

    /** A reference's schema with its overrides, kept until the reference leads to another schema. */
    static final class Use {
        final Map<String, Object> target;
        final Map<String, Object> node;

        Use(Map<String, Object> target, Map<String, Object> node) {
            this.target = target;
            this.node = node;
        }
    }

    /**
     * The schema a reference leads to, as this use of it has it: after the schema's own mutations come
     * the changes that mutations around the reference make, so the use has the last word, and every
     * other use stays as it is.
     */
    static Map<String, Object> referenceOf(Map<String, Object> node, Resolver resolve) {
        Map<String, Object> target = resolve.node((String) node.get("schema"));
        Object overrides = node.get(OVERRIDES);
        if (target == null || !(overrides instanceof List)) return target;
        Identity key = new Identity(node);
        Use use = resolve.uses().get(key);
        if (use == null || use.target != target) {
            List<Object> mutations = new ArrayList<>();
            if (target.get("mutations") instanceof List) mutations.addAll((List<?>) target.get("mutations"));
            mutations.addAll((List<?>) overrides);
            Map<String, Object> copy = new LinkedHashMap<>(target);
            copy.put("mutations", mutations);
            use = new Use(target, copy);
            resolve.uses().put(key, use);
        }
        return use.node;
    }

    /** What sits beside a reference and belongs to the use, so a path to it stays there. */
    private static final List<String> BESIDE_REFERENCE = Arrays.asList("schema", "messages", "annotations", "excluded");

    /** How much of an operation's path leads to a reference that the rest goes on past, or null. */
    static List<?> pastReference(Object rules, List<?> path) {
        Object node = rules;
        int index = 0;
        while (index < path.size()) {
            Object part = path.get(index);
            if (node instanceof Map && ((Map<?, ?>) node).get("schema") instanceof String && !BESIDE_REFERENCE.contains(part)) {
                return path.subList(0, index);
            }
            Object next = index + 1 < path.size() ? path.get(index + 1) : null;
            if ("properties".equals(part)) {
                node = Json.get(Json.get(node, "properties"), next == null ? null : String.valueOf(next));
            } else if ("items".equals(part) || "additionalProperties".equals(part)) {
                node = Json.get(node, (String) part);
            } else if ("oneOf".equals(part)) {
                Object branches = Json.get(node, "oneOf");
                node = branches instanceof List && next instanceof Number && ((Number) next).intValue() >= 0
                    && ((Number) next).intValue() < ((List<?>) branches).size() ? ((List<?>) branches).get(((Number) next).intValue()) : null;
            } else {
                return null;
            }
            index += "properties".equals(part) || "oneOf".equals(part) ? 2 : 1;
        }
        return null;
    }

    /** A node's annotations, over those of the schema it references, so the reference's own win. */
    static Map<String, Object> annotationsOf(Object node, Resolver resolve) {
        return annotationsOf(node, resolve, new HashSet<>());
    }

    private static Map<String, Object> annotationsOf(Object node, Resolver resolve, Set<String> seen) {
        Map<String, Object> map = Json.map(node);
        if (map == null) return null;
        Map<String, Object> own = Json.map(map.get("annotations"));
        String schema = Json.string(map.get("schema"));
        if (schema == null || !seen.add(schema)) return own;
        Map<String, Object> referenced = annotationsOf(referenceOf(map, resolve), resolve, seen);
        if (referenced != null && own != null) return Json.merge(referenced, own);
        return own != null ? own : referenced;
    }

    /** A node's {@code title} annotation, through the schema it references. */
    static String titleOf(Object node, Resolver resolve) {
        return ownTitle(annotationsOf(node, resolve));
    }

    /** A title, which text that is empty or all white space is not. */
    private static String ownTitle(Map<String, Object> annotations) {
        String title = annotations == null ? null : Json.string(annotations.get("title"));
        return title == null || Reading.trim(title).isEmpty() ? null : title;
    }

    /** What an {@code enum}'s {@code options} annotation says about one value, keyed by the value, or its JSON text. */
    static Map<String, Object> optionEntry(Map<String, Object> node, Object value) {
        Map<String, Object> options = Json.map(Json.get(node.get("annotations"), "options"));
        if (options == null) return null;
        String key = value instanceof String ? (String) value : Json.stringify(value);
        return Json.map(options.get(key));
    }

    /** Each choice's title, when every choice has one, for an {@code enum} issue's {@code titles}. */
    private static void putTitles(Map<String, Object> params, List<Map<String, Object>> entries) {
        List<Object> titles = new ArrayList<>();
        for (Map<String, Object> entry : entries) {
            Object title = entry == null ? null : entry.get("title");
            if (!(title instanceof String)) return;
            titles.add(title);
        }
        if (!titles.isEmpty()) params.put("titles", titles);
    }

    /** Schema messages around a field: its own node's, and a referenced schema's root's. */
    static List<Messages.Scope> ownScopes(Object node, int base, Resolver resolve, List<Messages.Scope> scopes) {
        return ownScopes(node, base, resolve, scopes, new HashSet<>());
    }

    private static List<Messages.Scope> ownScopes(Object node, int base, Resolver resolve, List<Messages.Scope> scopes,
            Set<String> seen) {
        Map<String, Object> map = Json.map(node);
        if (map == null) return scopes;
        Map<String, Object> messages = Json.map(map.get("messages"));
        if (messages != null) scopes.add(new Messages.Scope(messages, base));
        String schema = Json.string(map.get("schema"));
        if (schema != null && seen.add(schema)) ownScopes(referenceOf(map, resolve), base, resolve, scopes, seen);
        return scopes;
    }

    /**
     * What a node says of a value: the node a reference leads to, and for one with variants, its shared
     * fields with those of the variant the value says it is. Without a value, the shared fields alone.
     */
    static Map<String, Object> resolveNode(Object node, Resolver resolve) {
        return resolveNode(node, resolve, null);
    }

    static Map<String, Object> resolveNode(Object node, Resolver resolve, Object value) {
        Map<String, Object> resolved = followNode(node, resolve);
        // A variant can have variants of its own, though never more than a value can nest.
        int depth = 0;
        for (Map<String, Object> variant = resolved; variant != null && depth < MAX_REFERENCE_DEPTH;
                variant = resolved == null ? null : Variants.variantFor(resolved, value, resolve), depth++) {
            resolved = variant;
        }
        return resolved;
    }

    /** The node a reference leads to, through any chain of references. */
    static Map<String, Object> followNode(Object node, Resolver resolve) {
        // Only a reference needs to remember where it has been.
        Set<String> seen = null;
        Map<String, Object> current = Json.map(node);
        while (current != null) {
            String schema = Json.string(current.get("schema"));
            if (schema == null) return current;
            if (seen == null) seen = new HashSet<>();
            if (!seen.add(schema)) return null;
            current = referenceOf(current, resolve);
        }
        return null;
    }

    // oneOf

    /** The kinds of value a branch takes, or null when the branch alone cannot say. */
    private static Set<String> branchKinds(Map<String, Object> resolved) {
        if (resolved.get("oneOf") instanceof List) return null;
        Object type = resolved.get("type");
        if (type != null && !Boolean.FALSE.equals(type) && !"".equals(type)) {
            return new HashSet<>(List.of("integer".equals(type) ? "number" : String.valueOf(type)));
        }
        if (resolved.containsKey("const")) return new HashSet<>(List.of(Json.kindOf(resolved.get("const"))));
        if (resolved.get("enum") instanceof List) {
            Set<String> kinds = new HashSet<>();
            for (Object option : (List<?>) resolved.get("enum")) kinds.add(Json.kindOf(option));
            return kinds;
        }
        return null;
    }

    /** Whether a node is a {@code oneOf} whose every branch is a {@code const}, a list of choices like an {@code enum}. */
    static boolean isConstList(Map<String, Object> node, Resolver resolve) {
        List<?> branches = Json.list(node.get("oneOf"));
        if (branches == null || branches.isEmpty()) return false;
        for (Object branch : branches) {
            Map<String, Object> resolved = resolveNode(branch, resolve);
            if (resolved == null || !resolved.containsKey("const")) return false;
        }
        return true;
    }

    /** A {@code oneOf} of consts, which reports {@code enum} with its values, as an {@code enum} does. */
    private static Validator compileConstList(Map<String, Object> node, Resolver resolve) {
        List<?> branches = (List<?>) node.get("oneOf");
        return (value, run, at) -> {
            List<Object> options = new ArrayList<>();
            for (Object branch : branches) {
                Map<String, Object> resolved = resolveNode(branch, resolve);
                options.add(resolved == null ? null : resolved.get("const"));
            }
            for (Object option : options) if (Json.same(value, option)) return;
            List<Map<String, Object>> entries = new ArrayList<>();
            for (Object branch : branches) entries.add(annotationsOf(branch, resolve));
            Map<String, Object> params = params("options", options);
            putTitles(params, entries);
            report(run, at, "enum", params);
        };
    }

    /**
     * The one branch of a {@code oneOf} that takes a value's kind, or null when several do, none
     * does, or a branch cannot say what it takes.
     */
    static Object soleBranch(Map<String, Object> node, Object value, Resolver resolve) {
        String kind = Json.kindOf(value);
        Object sole = null;
        for (Object branch : (List<?>) node.get("oneOf")) {
            Map<String, Object> resolved = resolveNode(branch, resolve);
            Set<String> kinds = resolved == null ? null : branchKinds(resolved);
            if (kinds == null) return null;
            if (!kinds.contains(kind)) continue;
            if (sole != null) return null;
            sole = branch;
        }
        return sole;
    }

    /** The branches a {@code oneOf} selects by the kind of the value, kept until a schema changes. */
    private static final class OneOfSelect {
        /** The edition of the schemas they were worked out in, since a branch or a field of one can reference a schema. */
        final int edition;
        /** The branch each kind of value selects, or null when the branches do not tell their values apart by kind. */
        final Map<String, Integer> select;

        OneOfSelect(int edition, Map<String, Integer> select) {
            this.edition = edition;
            this.select = select;
        }
    }

    private static Validator compileOneOf(Map<String, Object> node, Resolver resolve) {
        boolean inPlaceBranches = true;
        for (Object branch : (List<?>) node.get("oneOf")) {
            // A nullable branch leads to what it wraps, which can be a reference too.
            inPlaceBranches = inPlaceBranches && !(branch instanceof Map
                && (((Map<?, ?>) branch).get("schema") != null || ((Map<?, ?>) branch).get("oneOf") != null));
        }
        if (inPlaceBranches) return isConstList(node, resolve) ? compileConstList(node, resolve) : compileBranches(node, resolve);
        // Whether branches that lead to other schemas are all constants is what those schemas say now, so it is asked at each call.
        Validator constants = compileConstList(node, resolve);
        Validator branches = compileBranches(node, resolve);
        return (value, run, at) -> (isConstList(node, resolve) ? constants : branches).validate(value, run, at);
    }

    private static Validator compileBranches(Map<String, Object> node, Resolver resolve) {
        List<?> branchNodes = (List<?>) node.get("oneOf");
        List<Validator> branches = new ArrayList<>();
        for (Object branch : branchNodes) branches.add(resolve.compile(branch));
        AtomicReference<OneOfSelect> cached = new AtomicReference<>();

        return (value, run, at) -> {
            // Objects told apart by a field: the one the value names judges it, with the shared fields.
            Map<String, Object> variant = Variants.variantFor(node, value, resolve);
            if (variant != null) {
                resolve.compile(variant).validate(value, run, at);
                return;
            }

            // Read before the branches, so what older schemas say is never kept as a newer edition's.
            int edition = resolve.edition();
            OneOfSelect current = cached.get();
            if (current == null || current.edition != edition) {
                // The branches are disjoint when no kind of value is taken by two of them, so a kind selects its branch.
                Map<String, Integer> select = new HashMap<>();
                for (int index = 0; select != null && index < branchNodes.size(); index++) {
                    Map<String, Object> resolved = resolveNode(branchNodes.get(index), resolve);
                    Set<String> kinds = resolved == null ? null : branchKinds(resolved);
                    if (kinds == null) select = null;
                    else for (String kind : kinds) {
                        if (select.putIfAbsent(kind, index) != null) { select = null; break; }
                    }
                }
                current = new OneOfSelect(edition, select);
                cached.set(current);
            }

            if (current.select != null) {
                // The value's type selects a branch, whose own issues are the ones reported.
                Integer selected = current.select.get(Json.kindOf(value));
                if (selected == null) report(run, at, "oneOf", params("matches", 0));
                else branches.get(selected).validate(value, run, at);
                return;
            }

            int matches = 0;
            Object takenBranch = null;
            Object takenRead = null;
            Reading reading = run.reading;
            for (int index = 0; index < branches.size(); index++) {
                Object branch = branchNodes.get(index);
                Run.Trial trial = tryBranch(branch, branches.get(index), value, run, at);
                if (trial.failed) continue;
                matches++;
                takenBranch = branch;
                takenRead = trial.read;
            }
            if (matches != 1) report(run, at, "oneOf", params("matches", matches));
            else if (reading != null) reading.took(node, value, takenBranch, takenRead);
        };
    }

    /**
     * Whether a branch takes a value. Branches that lead to the same schema again, as a filter's or a
     * tree's do, would try what is inside the value once for each branch around it, twice as often with
     * every level, so inside a branch being tried an object or a list is tried once by each branch, and
     * answers the same from then on. Outside one, a walk comes to each value once.
     */
    private static Run.Trial tryBranch(Object branch, Validator validate, Object value, Run run, Position at) {
        List<Run.Trial> kept = null;
        int level = at.pathLength();
        String followed = "";
        if (run.trial && (value instanceof Map || value instanceof List)) {
            kept = run.trialsOf(branch, value);
            // A reference followed at this very value is one the branch cannot come back to.
            List<Object> following = run.following;
            for (int last = following == null ? -1 : following.size() - 2; last >= 0 && (Integer) following.get(last + 1) == level; last -= 2) {
                followed += Json.stringify(following.get(last)) + ",";
            }
            // What is beside the value is part of the question, since a limit can be looked up by a field there.
            for (Run.Trial trial : kept) {
                if (trial.around == run.around && trial.level == level && trial.depth == run.depth && trial.followed.equals(followed)) {
                    return trial;
                }
            }
        }
        // Each branch can exclude, trim or leave blank other fields than the next.
        Object read = run.reading != null ? run.reading.read(branch, value) : value;
        Run own = run.trial();
        validate.validate(read, own, at);
        Run.Trial trial = new Run.Trial(run.around, level, run.depth, followed, own.failed, read);
        if (kept != null) kept.add(trial);
        return trial;
    }

    // Typed rules

    /** One type's rules: {@code rules} is the node itself, or a copy whose keywords hold what they read. */
    private interface Part {
        void validate(Object value, Run run, Position at, Map<String, Object> rules);
    }

    /** What a type's rules take from a node, worked out once for the node itself and again for a copy that holds what it read. */
    private static final class OfRules<T> {
        private final Map<String, Object> node;
        private final T own;
        private final java.util.function.Function<Map<String, Object>, T> take;

        OfRules(Map<String, Object> node, java.util.function.Function<Map<String, Object>, T> take) {
            this.node = node;
            this.take = take;
            this.own = take.apply(node);
        }

        T of(Map<String, Object> rules) {
            return rules == node ? own : take.apply(rules);
        }
    }

    /** A keyword that holds a number, or null without one. */
    private static Number numberIn(Map<String, Object> node, String keyword) {
        Object value = node.get(keyword);
        return value instanceof Number ? (Number) value : null;
    }

    private static Part compileString(Map<String, Object> node, Resolver resolve) {
        OfRules<Number[]> lengths = new OfRules<>(node, rules -> new Number[] {numberIn(rules, "minLength"), numberIn(rules, "maxLength")});
        Object format = node.get("format");
        String source = Json.string(node.get("pattern"));
        Pattern pattern = source == null ? null : Patterns.compile(source);

        return (value, run, at, rules) -> {
            String text = (String) value;
            Number[] bounds = lengths.of(rules);
            Number minLength = bounds[0];
            Number maxLength = bounds[1];
            if (format != null && !Formats.matches(format, text)) report(run, at, "format", params("format", format));
            if (minLength != null || maxLength != null) {
                // Code points lie between half the UTF-16 length, rounded up, and the whole of it, so they are
                // counted only when those bounds do not settle both limits.
                int units = text.length();
                boolean settled = (minLength == null || (units + 1) / 2 >= Json.number(minLength))
                    && (maxLength == null || units <= Json.number(maxLength));
                if (!settled) {
                    int length = Json.codePointLength(text);
                    if (minLength != null && length < Json.number(minLength)) {
                        report(run, at, "minLength", params("minLength", minLength, "length", length));
                    }
                    if (maxLength != null && length > Json.number(maxLength)) {
                        report(run, at, "maxLength", params("maxLength", maxLength, "length", length));
                    }
                }
            }
            if (source != null) {
                if (pattern == null) {
                    // A pattern Java cannot compile fails closed, since no value can be shown to match it.
                    resolve.unsupportedPattern(source);
                    report(run, at, "pattern", params("pattern", source));
                } else if (!Patterns.finds(pattern, text)) {
                    report(run, at, "pattern", params("pattern", source));
                }
            }
        };
    }

    /** The keywords a number's rules hold, each only when it is a number. */
    static Number[] numbersOf(Map<String, Object> node) {
        return new Number[] {numberIn(node, "minimum"), numberIn(node, "maximum"), numberIn(node, "exclusiveMinimum"),
            numberIn(node, "exclusiveMaximum"), numberIn(node, "multipleOf")};
    }

    private static Part compileNumber(Map<String, Object> node) {
        OfRules<Number[]> numbers = new OfRules<>(node, Engine::numbersOf);
        return (value, run, at, rules) -> {
            Number[] each = numbers.of(rules);
            double number = Json.number(value);
            if (each[0] != null && number < Json.number(each[0])) report(run, at, "minimum", params("minimum", each[0], "value", value));
            if (each[1] != null && number > Json.number(each[1])) report(run, at, "maximum", params("maximum", each[1], "value", value));
            if (each[2] != null && number <= Json.number(each[2])) {
                report(run, at, "exclusiveMinimum", params("exclusiveMinimum", each[2], "value", value));
            }
            if (each[3] != null && number >= Json.number(each[3])) {
                report(run, at, "exclusiveMaximum", params("exclusiveMaximum", each[3], "value", value));
            }
            if (each[4] != null && number % Json.number(each[4]) != 0) {
                report(run, at, "multipleOf", params("multipleOf", each[4], "value", value));
            }
        };
    }

    /**
     * A value as text that two values share when {@link Json#same} calls them the same, so a repeat
     * in a long list is found in one pass over it.
     */
    static String textOf(Object value) {
        StringBuilder out = new StringBuilder();
        writeText(out, value, 0);
        return out.toString();
    }

    /** How deep {@link #textOf} reads a value. */
    private static final int MAX_TEXT_DEPTH = 1024;

    private static void writeText(StringBuilder out, Object value, int depth) {
        // Deeper than any schema reads, two values are the same, so a hostile one cannot run the stack out.
        if (depth > MAX_TEXT_DEPTH) {
            out.append('\u2026');
        } else if (value instanceof List) {
            out.append('[');
            boolean first = true;
            for (Object item : (List<?>) value) {
                if (!first) out.append(',');
                first = false;
                writeText(out, item, depth + 1);
            }
            out.append(']');
        } else if (value instanceof Map) {
            List<String> keys = new ArrayList<>();
            for (Object key : ((Map<?, ?>) value).keySet()) keys.add(String.valueOf(key));
            Collections.sort(keys);
            out.append('{');
            boolean first = true;
            for (String key : keys) {
                if (!first) out.append(',');
                first = false;
                out.append(Json.stringify(key)).append(':');
                writeText(out, ((Map<?, ?>) value).get(key), depth + 1);
            }
            out.append('}');
        } else if (value instanceof Number) {
            out.append(Json.numberText((Number) value));
        } else {
            out.append(Json.stringify(value));
        }
    }

    /** The index of the first item that repeats an earlier one, or -1. */
    private static int repeatedAt(List<?> list) {
        Set<String> seen = new HashSet<>();
        for (int index = 0; index < list.size(); index++) if (!seen.add(textOf(list.get(index)))) return index;
        return -1;
    }

    private static Part compileArray(Map<String, Object> node, Resolver resolve) {
        OfRules<Number[]> counts = new OfRules<>(node, rules -> new Number[] {numberIn(rules, "minItems"), numberIn(rules, "maxItems")});
        Validator items = node.containsKey("items") ? resolve.compile(node.get("items")) : null;
        boolean unique = Boolean.TRUE.equals(node.get("uniqueItems"));
        return (value, run, at, rules) -> {
            List<?> list = (List<?>) value;
            Number[] each = counts.of(rules);
            if (each[0] != null && list.size() < Json.number(each[0])) {
                report(run, at, "minItems", params("minItems", each[0], "count", list.size()));
            }
            if (each[1] != null && list.size() > Json.number(each[1])) {
                report(run, at, "maxItems", params("maxItems", each[1], "count", list.size()));
            }
            int repeated = unique ? repeatedAt(list) : -1;
            if (repeated != -1) report(run, at, "uniqueItems", params("index", repeated));
            for (int index = 0; index < list.size(); index++) {
                Position item = at.item(index);
                if (items != null) items.validate(list.get(index), run, item);
                else if (!(list.get(index) instanceof String)) {
                    // An array without `items` holds strings only.
                    report(run, item, "type", params("type", "string", "received", Json.kindOf(list.get(index))));
                }
            }
        };
    }

    /**
     * The keys an object requires for a value, in order, each with the key that asks for it, or null for
     * one {@code required} lists: those, then for each key of {@code dependentRequired} the value has,
     * the ones it brings. Each comes once.
     */
    static Map<String, String> requiredKeys(Map<String, Object> node, Object value) {
        Map<String, String> keys = new LinkedHashMap<>();
        if (node.get("required") instanceof List) {
            for (Object key : (List<?>) node.get("required")) keys.put(String.valueOf(key), null);
        }
        Map<String, Object> dependent = Json.map(node.get("dependentRequired"));
        if (dependent != null) {
            // In name order, so a key two others bring names the same one in every SDK.
            List<String> triggers = new ArrayList<>(dependent.keySet());
            triggers.sort(Derived::compareNames);
            for (String trigger : triggers) {
                Object brings = dependent.get(trigger);
                if (!(brings instanceof List) || !Json.has(value, trigger)) continue;
                for (Object key : (List<?>) brings) {
                    if (!keys.containsKey(String.valueOf(key))) keys.put(String.valueOf(key), trigger);
                }
            }
        }
        return keys;
    }

    private static Validator compileObject(Map<String, Object> node, Resolver resolve) {
        Map<String, Object> properties = Json.map(node.get("properties"));
        Map<String, Validator> compiled = new LinkedHashMap<>();
        if (properties != null) {
            for (Map.Entry<String, Object> entry : properties.entrySet()) {
                compiled.put(entry.getKey(), resolve.compile(entry.getValue()));
            }
        }
        // Without `dependentRequired`, what an object requires is the same for every value.
        String[] always = node.get("dependentRequired") instanceof Map ? null
            : requiredKeys(node, Collections.emptyMap()).keySet().toArray(new String[0]);
        boolean hasAdditional = node.containsKey("additionalProperties");
        Object additional = node.get("additionalProperties");
        Validator compiledAdditional = additional instanceof Map ? resolve.compile(additional) : null;
        // Anything but `true` or a schema, `false` included, takes no key beyond `properties`.
        boolean closed = hasAdditional && !Boolean.TRUE.equals(additional) && compiledAdditional == null;
        boolean additionalAny = Boolean.TRUE.equals(additional);

        return (value, run, at) -> {
            Map<?, ?> object = (Map<?, ?>) value;

            // Each key the object requires must be there, whatever `properties` holds.
            if (always != null) {
                for (String key : always) if (!object.containsKey(key)) reportMissing(run, at, key, null, properties, resolve);
            } else {
                for (Map.Entry<String, String> entry : requiredKeys(node, object).entrySet()) {
                    if (!object.containsKey(entry.getKey())) reportMissing(run, at, entry.getKey(), entry.getValue(), properties, resolve);
                }
            }

            // Every validator below puts back the object it found, so it is set once for the fields.
            Object outer = run.around;
            run.around = object;
            for (Map.Entry<?, ?> entry : object.entrySet()) {
                Object name = entry.getKey();
                String key = name instanceof String ? (String) name : String.valueOf(name);
                Object child = entry.getValue();
                Validator property = compiled.get(key);
                if (property != null) {
                    property.validate(child, run, at.child(key, key));
                } else if (additionalAny) {
                    continue;
                } else if (compiledAdditional != null) {
                    compiledAdditional.validate(child, run, at.child(key, "*"));
                } else {
                    rejectExtra(run, at, key, child, properties != null || closed);
                }
            }
            run.around = outer;
        };
    }

    /** A key the object has no field for, which is refused unless the object takes any key. */
    private static void rejectExtra(Run run, Position at, String key, Object child, boolean refused) {
        if (refused) {
            // An extra key has no field of its own, so the object that rejects it words its issue, without a title.
            report(run, at.child(key, null), "additionalProperties", params("key", key));
        } else if (!Json.isPrimitive(child)) {
            // Without `properties` or `additionalProperties`, an object is flat.
            report(run, at.child(key, null),
                "type", params("type", "primitive", "received", Json.kindOf(child)));
        }
    }

    /** A required key the object lacks, unless it does not apply, reported at the key with the messages and title of its field. */
    private static void reportMissing(Run run, Position at, String key, String dependentOn, Map<String, Object> properties,
            Resolver resolve) {
        Object field = properties == null ? null : properties.get(key);
        // What does not apply is never asked for.
        if (Boolean.TRUE.equals(Json.get(field, "excluded"))) return;
        report(run, missingField(at, key, field, resolve), "required",
            missingParams(key, dependentOn));
    }

    /**
     * The most references a validation follows inside one another, which limits how deep a value
     * can nest through them: a tree whose nodes each reference the tree's schema can be 128 levels
     * deep. A loop of references at one value, which lint rejects, reaches the limit too. Past it,
     * the walk fails closed.
     */
    static final int MAX_REFERENCE_DEPTH = 128;

    private static Validator compileRules(Map<String, Object> node, Resolver resolve) {
        String reference = Json.string(node.get("schema"));
        if (reference != null) {
            return (value, run, at) -> {
                int level = at.pathLength();
                if (run.following == null) run.following = new ArrayList<>();
                // A walk only goes deeper into the value, so the same key at the same depth is the same value.
                boolean loops = run.depth >= MAX_REFERENCE_DEPTH;
                for (int index = run.following.size() - 2; !loops && index >= 0; index -= 2) {
                    loops = run.following.get(index).equals(reference) && (Integer) run.following.get(index + 1) == level;
                }
                if (loops) {
                    resolve.referenceTooDeep(run.schema);
                    report(run, at, "refineError", new LinkedHashMap<>());
                    return;
                }
                Map<String, Object> target = referenceOf(node, resolve);
                if (target == null) {
                    report(run, at, "schemaNotFound", params("schema", reference));
                    return;
                }
                run.depth++;
                run.following.add(reference);
                run.following.add(level);
                try {
                    resolve.compile(target).validate(value, run, at);
                } finally {
                    run.depth--;
                    run.following.remove(run.following.size() - 1);
                    run.following.remove(run.following.size() - 1);
                }
            };
        }

        if (node.get("oneOf") instanceof List) return compileOneOf(node, resolve);

        Typed ofType = new Typed(node, resolve);
        // A listed date, timestamp or version must still be one, so its typed rules run after the value matches.
        Validator typed = node.get("format") != null ? ofType : null;

        if (node.containsKey("const")) {
            Object constant = node.get("const");
            return (value, run, at) -> {
                if (!Json.same(value, constant)) report(run, at, "const", params("const", constant));
                else if (typed != null) typed.validate(value, run, at);
            };
        }

        List<String> names = Keywords.readKeywords(node);
        if (!names.isEmpty()) {
            return (value, run, at) -> {
                // An SDK whose evaluations read nothing for a package cannot say what a source holds,
                // while a table written in place, with a key from a field beside it, needs none of it.
                boolean[] unread = {false};
                Keywords.Reader reader = run.read();
                Keywords.Reader read = reader != null ? reader : source -> {
                    unread[0] = true;
                    return ConditionReader.ABSENT;
                };
                Keywords.Resolved found = Keywords.resolveKeywords(node, names, read, run.around);
                if (unread[0] || found.problem != null) {
                    if (found.problem != null && !unread[0]) resolve.readFailed(found.problem, run.schema);
                    else resolve.keywordUnsupported(run.schema, names.get(0), null);
                    report(run, at, "refineError", new LinkedHashMap<>());
                    return;
                }
                for (String[] skipped : found.skipped) resolve.readSkipped(run.schema, skipped[0], skipped[1]);
                if (found.rules.get("enum") instanceof List) {
                    listed(node, (List<?>) found.rules.get("enum"), value, run, at, typed);
                } else {
                    ofType.validate(value, run, at, found.rules);
                }
            };
        }

        if (node.get("enum") instanceof List) {
            List<?> options = (List<?>) node.get("enum");
            Plain plain = Plain.of(options);
            return (value, run, at) -> {
                // A value that is one of plain choices is found without comparing each, and the deep comparison words the issue of one that is not.
                if (plain != null && plain.has(value)) {
                    if (typed != null) typed.validate(value, run, at);
                    return;
                }
                listed(node, options, value, run, at, typed);
            };
        }

        return ofType;
    }

    /** An {@code enum} of text, numbers, booleans and null, which a lookup finds a value in. */
    private static final class Plain {
        private final java.util.Set<String> strings = new HashSet<>();
        private final java.util.Set<Double> numbers = new HashSet<>();
        private boolean yes;
        private boolean no;
        private boolean nothing;

        static Plain of(List<?> options) {
            Plain plain = new Plain();
            for (Object option : options) {
                if (option instanceof String) plain.strings.add((String) option);
                else if (option instanceof Number) {
                    // Numbers are the same when they are the same double, so zero is zero whichever way it is signed.
                    double number = Json.number(option);
                    plain.numbers.add(number == 0 ? 0.0 : number);
                } else if (option instanceof Boolean) {
                    if ((Boolean) option) plain.yes = true;
                    else plain.no = true;
                } else if (option == null) plain.nothing = true;
                else return null;
            }
            return plain;
        }

        boolean has(Object value) {
            if (value instanceof String) return strings.contains(value);
            if (value instanceof Number) {
                double number = Json.number(value);
                return !Double.isNaN(number) && numbers.contains(number == 0 ? 0.0 : number);
            }
            if (value instanceof Boolean) return (Boolean) value ? yes : no;
            return value == null && nothing;
        }
    }

    /** Reports an {@code enum} issue for a value none of the options equal, and runs the typed rules for one that does. */
    private static void listed(Map<String, Object> node, List<?> options, Object value, Run run, Position at, Validator typed) {
        for (Object option : options) {
            if (Json.same(value, option)) {
                if (typed != null) typed.validate(value, run, at);
                return;
            }
        }
        List<Map<String, Object>> entries = new ArrayList<>();
        for (Object option : options) entries.add(optionEntry(node, option));
        Map<String, Object> params = params("options", new ArrayList<>(options));
        putTitles(params, entries);
        report(run, at, "enum", params);
    }

    /**
     * A node's rules by its type: the type itself, then the keywords that type takes. It answers for the
     * node as it is, and for a copy whose keywords hold what they read. A node with a type checks the
     * kind of the value once and runs only that type's keywords, and a type without keywords of its own
     * runs nothing after the kind.
     */
    private static final class Typed implements Validator {
        private static final int UNTYPED = 0, STRING = 1, INTEGER = 2, NUMBER = 3, BOOLEAN = 4, ARRAY = 5, OBJECT = 6, UNKNOWN = 7;

        private final Map<String, Object> node;
        private final int kind;
        private final Part string;
        private final Part number;
        private final Part array;
        private final Validator object;

        Typed(Map<String, Object> node, Resolver resolve) {
            this.node = node;
            String type = Json.string(node.get("type"));
            // A type it does not know, such as `null` or any other name, fails every value.
            if (!node.containsKey("type")) kind = UNTYPED;
            else if (type == null) kind = UNKNOWN;
            else switch (type) {
                case "string": kind = STRING; break;
                case "integer": kind = INTEGER; break;
                case "number": kind = NUMBER; break;
                case "boolean": kind = BOOLEAN; break;
                case "array": kind = ARRAY; break;
                case "object": kind = OBJECT; break;
                default: kind = UNKNOWN;
            }
            // With a type, only its own keywords can apply, so only they are compiled, and a type with none has nothing to run.
            boolean any = kind == UNTYPED;
            this.string = (any || kind == STRING) && hasAny(node, "minLength", "maxLength", "format", "pattern") ? compileString(node, resolve) : null;
            this.number = (any || kind == INTEGER || kind == NUMBER)
                && hasAny(node, "minimum", "maximum", "exclusiveMinimum", "exclusiveMaximum", "multipleOf") ? compileNumber(node) : null;
            this.array = any || kind == ARRAY ? compileArray(node, resolve) : null;
            this.object = any || kind == OBJECT ? compileObject(node, resolve) : null;
        }

        private static boolean hasAny(Map<String, Object> node, String... keywords) {
            for (String keyword : keywords) if (node.containsKey(keyword)) return true;
            return false;
        }

        @Override
        public void validate(Object value, Run run, Position at) {
            validate(value, run, at, node);
        }

        void validate(Object value, Run run, Position at, Map<String, Object> rules) {
            switch (kind) {
                case STRING:
                    if (!(value instanceof String)) wrong(value, run, at);
                    else if (string != null) string.validate(value, run, at, rules);
                    return;
                case INTEGER:
                    if (!Json.isInteger(value)) wrong(value, run, at);
                    else if (number != null) number.validate(value, run, at, rules);
                    return;
                case NUMBER:
                    if (!Json.isFiniteNumber(value)) wrong(value, run, at);
                    else if (number != null) number.validate(value, run, at, rules);
                    return;
                case BOOLEAN:
                    if (!(value instanceof Boolean)) wrong(value, run, at);
                    return;
                case ARRAY:
                    if (!(value instanceof List)) wrong(value, run, at);
                    else array.validate(value, run, at, rules);
                    return;
                case OBJECT:
                    if (!(value instanceof Map)) wrong(value, run, at);
                    else object.validate(value, run, at);
                    return;
                case UNKNOWN:
                    wrong(value, run, at);
                    return;
                default:
                    if (value instanceof String) { if (string != null) string.validate(value, run, at, rules); }
                    else if (value instanceof Number) { if (number != null) number.validate(value, run, at, rules); }
                    else if (value instanceof List) array.validate(value, run, at, rules);
                    else if (value instanceof Map) object.validate(value, run, at);
            }
        }

        private void wrong(Object value, Run run, Position at) {
            report(run, at, "type", params("type", node.get("type"), "received", Json.kindOf(value)));
        }
    }

    // Reading what conditions read

    /** The value at a dot path inside a value, for {@code input} leaves, or {@link ConditionReader#ABSENT}. */
    static Object readInput(Object value, String path) {
        Object current = value;
        for (String part : path.split("\\.", -1)) {
            if (current instanceof Map) {
                Map<?, ?> map = (Map<?, ?>) current;
                if (!map.containsKey(part)) return ConditionReader.ABSENT;
                current = map.get(part);
            } else if (current instanceof List) {
                // A list's own keys are its indexes, as JavaScript reads `items.0.name`.
                List<?> list = (List<?>) current;
                if (!part.matches("0|[1-9][0-9]{0,8}") || Integer.parseInt(part) >= list.size()) {
                    return "length".equals(part) ? list.size() : ConditionReader.ABSENT;
                }
                current = list.get(Integer.parseInt(part));
            } else {
                return ConditionReader.ABSENT;
            }
        }
        return current;
    }

    /** A reader of the value at a node, so a mutation in {@code address} reads the address's own fields. */
    static ConditionReader inputReader(Object value) {
        return path -> readInput(value, path);
    }

    /** Conditions as a tree, since datafiles can carry them as JSON text, as features' are. */
    static Object conditionTree(Object conditions) {
        if (!(conditions instanceof String)) return conditions;
        // As the SDK reads it, white space may come first.
        String text = Reading.trim((String) conditions);
        if (text.isEmpty() || "{[\"".indexOf(text.charAt(0)) == -1) return conditions;
        try {
            return JSON.readValue(text, Object.class);
        } catch (Exception invalid) {
            return null;
        }
    }

    /** Whether conditions read anything but the value validated: a segment, an attribute, a variable or a feature. */
    static boolean readsOutside(Object conditions) {
        Object tree = conditionTree(conditions);
        if (tree instanceof List) {
            for (Object item : (List<?>) tree) if (readsOutside(item)) return true;
            return false;
        }
        if (!(tree instanceof Map)) return tree instanceof String && !"*".equals(tree);
        Map<?, ?> map = (Map<?, ?>) tree;
        boolean grouped = false;
        for (String group : List.of("and", "or", "not")) {
            if (!map.containsKey(group)) continue;
            grouped = true;
            if (readsOutside(map.get(group))) return true;
        }
        if (grouped) return false;
        Object from = map.get("valueFrom");
        return map.get("input") == null || (from instanceof Map && ((Map<?, ?>) from).get("input") == null);
    }

    /** Calls back with the input paths conditions read, in {@code input} and {@code valueFrom}, through every group. */
    static void inputsOf(Object conditions, java.util.function.Consumer<String> found) {
        Object tree = conditionTree(conditions);
        if (tree instanceof List) {
            for (Object item : (List<?>) tree) inputsOf(item, found);
            return;
        }
        if (!(tree instanceof Map)) return;
        Map<?, ?> map = (Map<?, ?>) tree;
        if (map.get("input") instanceof String) found.accept((String) map.get("input"));
        if (Json.get(map.get("valueFrom"), "input") instanceof String) found.accept((String) Json.get(map.get("valueFrom"), "input"));
        for (String group : List.of("and", "or", "not")) inputsOf(map.get(group), found);
    }

    // Mutations

    /** Stands for a branch of a {@code oneOf} in a rule's path, since a value says which one it is, and a path does not. */
    private static final Integer ANY_BRANCH = -1;

    /** The first branch of a node's {@code oneOf} written in place that passes a test. */
    private static Map<String, Object> branchWith(Map<String, Object> node, java.util.function.Predicate<Object> test) {
        if (!(node.get("oneOf") instanceof List)) return null;
        for (Object branch : (List<?>) node.get("oneOf")) if (test.test(branch)) return Json.map(branch);
        return null;
    }

    /**
     * Where the rule an issue reports sits in a node's rules, such as {@code properties.taxId.pattern},
     * appended to {@code at}, and whether the walk reached it, which it does not through a reference.
     */
    private static boolean ruleOf(Object rules, List<Object> path, SchemaIssue issue, Resolver resolve, List<Object> at) {
        String code = issue.getCode();
        // A missing or an extra key is a rule of the object around it.
        boolean parent = code.equals("required") || code.equals("additionalProperties");
        List<Object> steps = parent ? path.subList(0, path.size() - 1) : path;
        Object current = rules;
        for (Object step : steps) {
            Map<String, Object> node = Json.map(current);
            if (node == null) return false;
            Map<String, Object> properties = Json.map(node.get("properties"));
            if (step instanceof String && properties != null && properties.containsKey(step)) {
                at.add("properties");
                at.add(step);
                current = properties.get(step);
            } else if (step instanceof Integer && node.get("items") instanceof Map) {
                at.add("items");
                current = node.get("items");
            } else if (node.get("additionalProperties") instanceof Map) {
                at.add("additionalProperties");
                current = node.get("additionalProperties");
            } else {
                Map<String, Object> branch = branchWith(node, each -> Json.get(Json.get(each, "properties"), String.valueOf(step)) != null);
                if (branch == null) return false;
                at.add("oneOf");
                at.add(ANY_BRANCH);
                at.add("properties");
                at.add(step);
                current = Json.map(branch.get("properties")).get(String.valueOf(step));
            }
        }
        // A reference's rules are the schema's it leads to, where a change to this use names itself.
        if (current instanceof Map && ((Map<?, ?>) current).get("schema") instanceof String) return false;
        if (code.equals("required")) {
            String key = String.valueOf(issue.getParams().get("key"));
            Object trigger = issue.getParams().get("dependentOn");
            List<Object> list = trigger == null ? List.of("required") : List.of("dependentRequired", trigger);
            java.util.function.Predicate<Object> asks = each -> {
                Object keys = each;
                for (Object name : list) keys = Json.get(keys, String.valueOf(name));
                return keys instanceof List && ((List<?>) keys).contains(key);
            };
            Map<String, Object> node = current instanceof Map ? Json.map(current) : new LinkedHashMap<>();
            Variants.Found variants = Variants.variantsOf(node, resolve);
            // Which variant it is, is always asked for while there are variants, so only a change to which branches
            // there are is about it, never one inside a branch. A variant can ask for its own fields.
            if (variants != null && variants.key.equals(key)) {
                at.add("oneOf");
                at.add(ANY_BRANCH);
                return false;
            }
            if (!asks.test(node) && branchWith(node, asks) != null) {
                at.add("oneOf");
                at.add(ANY_BRANCH);
                at.addAll(list);
            } else at.addAll(list);
        } else if (code.equals("additionalProperties")) {
            at.add("properties");
            at.add(path.get(path.size() - 1));
        } else if (code.equals("enum") && current instanceof Map && isConstList(Json.map(current), resolve)) {
            // A list of consts reports `enum` for itself, so its rule is its `oneOf`, branches and all.
            at.add("oneOf");
        } else at.add(code);
        return true;
    }

    /**
     * Whether an operation that reaches what an object requires has to do with the key an issue is
     * about: one that adds a key to the list, or takes one out, is about that key alone, while one that
     * sets the list is about all of it.
     */
    private static boolean asksFor(Map<String, Object> operation, List<Object> rule, SchemaIssue issue) {
        if (!issue.getCode().equals("required")) return true;
        // A change to which branches there are is about the field that tells them apart, whatever it does.
        if (!rule.isEmpty() && ANY_BRANCH.equals(rule.get(rule.size() - 1))) return true;
        Object own = operation.get("own");
        Object key = issue.getParams().get("key");
        if (own instanceof List) return ((List<?>) own).contains(issue.getParams().get("dependentOn") != null
            ? issue.getParams().get("dependentOn") : key);
        List<?> path = Json.list(operation.get("path"));
        return path.size() < rule.size() || "set".equals(operation.get("op")) || (key != null && key.equals(operation.get("value")));
    }

    /** Whether an operation's path reaches a rule, as a prefix of it or, when the rule was reached, beyond it. */
    private static boolean reaches(List<?> operation, List<Object> rule, boolean whole) {
        for (int index = 0; index < Math.min(operation.size(), rule.size()); index++) {
            Object part = operation.get(index);
            // A selector picks an item by its fields, as any item can.
            if (part instanceof Map || ANY_BRANCH.equals(rule.get(index))) continue;
            if (!samePart(part, rule.get(index))) return false;
        }
        return operation.size() <= rule.size() || whole;
    }

    private static boolean samePart(Object part, Object rule) {
        if (part instanceof Number && rule instanceof Number) return Json.number(part) == Json.number(rule);
        return part != null && part.equals(rule);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> mutationsOf(Map<String, Object> node) {
        List<Map<String, Object>> mutations = new ArrayList<>();
        if (node.get("mutations") instanceof List) {
            for (Object mutation : (List<?>) node.get("mutations")) {
                mutations.add(mutation instanceof Map ? (Map<String, Object>) mutation : new LinkedHashMap<>());
            }
        }
        return mutations;
    }

    static boolean hasMutations(Object node) {
        Object mutations = Json.get(node, "mutations");
        return mutations instanceof List && !((List<?>) mutations).isEmpty();
    }

    /** Which of a node's mutations match the value at it, as an id such as {@code 0,2,}. */
    static String matchingMutations(Map<String, Object> node, Object value, Matcher match) {
        return matchingMutations(node, null, value, match);
    }

    /**
     * Which of a node's mutations, read once when it compiles or null, match the value at it. A validation asks
     * its evaluation once for each node and value, since reading a value and judging it ask the same thing.
     */
    private static String matchingMutations(Map<String, Object> node, List<Map<String, Object>> known, Object value, Matcher match) {
        Store.Scope scope = match instanceof Store.Scope ? (Store.Scope) match : null;
        if (scope != null) {
            String asked = scope.recall(node, value);
            if (asked != null) return asked;
        }
        List<Map<String, Object>> mutations = known != null ? known : mutationsOf(node);
        ConditionReader input = inputReader(value);
        StringBuilder id = new StringBuilder();
        for (int index = 0; index < mutations.size(); index++) {
            if (match.match(mutations.get(index).get("conditions"), input)) id.append(index).append(',');
        }
        String matched = id.toString();
        if (scope != null) scope.remember(node, value, matched);
        return matched;
    }

    /** The indexes of the mutations an id such as {@code 0,2,} names, in order. */
    private static List<Integer> matchedOf(String id) {
        List<Integer> matched = new ArrayList<>();
        for (String index : id.split(",")) if (!index.isEmpty()) matched.add(Integer.parseInt(index));
        return matched;
    }

    /** The value a path of keys and indexes leads to in a node's rules, or null. */
    private static Object valueAt(Object rules, List<?> path) {
        Object current = rules;
        for (Object part : path) {
            if (current instanceof List && part instanceof Number) {
                int index = ((Number) part).intValue();
                current = index >= 0 && index < ((List<?>) current).size() ? ((List<?>) current).get(index) : null;
            } else if (part instanceof String) current = Json.get(current, (String) part);
            else return null;
        }
        return current;
    }

    /** An operation as the SDK takes it, without what the schema attribution notes beside it. */
    private static Map<String, Object> plainOperation(Object operation) {
        Map<String, Object> copy = new LinkedHashMap<>(Json.map(operation));
        copy.remove("own");
        return copy;
    }

    private static Object apply(Object rules, List<?> operations) {
        List<Object> plain = new ArrayList<>(operations.size());
        for (Object operation : operations) plain.add(operation instanceof Map ? plainOperation(operation) : operation);
        return VariableMutations.applyVariableOperations(rules, plain);
    }

    /** The operations the SDK knows, whose paths must reach what they change. The SDK refuses any other. */
    private static final List<String> OPERATIONS = Arrays.asList("set", "append", "appendUnique", "removeValue", "prepend",
        "before", "after", "remove");

    private static final Object NOTHING = new Object();

    /** What one part of an operation's path reaches in a node's rules, or {@link #NOTHING}. */
    private static Object reachedBy(Object current, Object part) {
        if (current instanceof List) {
            List<?> list = (List<?>) current;
            if (part instanceof Number) {
                double at = Json.number(part);
                return at >= 0 && at < list.size() && at == Math.rint(at) ? list.get((int) at) : NOTHING;
            }
            Map<String, Object> select = part instanceof Map ? Json.map(((Map<?, ?>) part).get("select")) : null;
            if (select == null || !(select.get("property") instanceof String) || !(select.get("values") instanceof List)) return NOTHING;
            String property = (String) select.get("property");
            // An item a selector picks, as the SDK picks it.
            for (Object item : list) {
                if (item instanceof Map && ((Map<?, ?>) item).containsKey(property)
                        && ((List<?>) select.get("values")).contains(((Map<?, ?>) item).get(property))) {
                    return item;
                }
            }
            return NOTHING;
        }
        if (current instanceof Map && part instanceof String && ((Map<?, ?>) current).containsKey(part)) {
            return ((Map<?, ?>) current).get(part);
        }
        return NOTHING;
    }

    /**
     * Whether an operation's path reaches what it changes, as lint requires: every part must be there, but for a
     * {@code set} that adds a key to an object, or an item at a list's end. The SDK applies a variable's
     * operations that reach nothing as if they did, and a schema's mutation that does is from a datafile lint
     * never checked, which fails closed.
     */
    private static boolean operationReaches(Object rules, String op, List<?> path) {
        Object current = rules;
        for (int index = 0; index < path.size(); index++) {
            Object part = path.get(index);
            Object next = reachedBy(current, part);
            if (next == NOTHING) {
                if (index != path.size() - 1 || !"set".equals(op)) return false;
                return current instanceof List ? part instanceof Number && Json.number(part) == ((List<?>) current).size()
                    : current instanceof Map && part instanceof String;
            }
            current = next;
        }
        return true;
    }

    /**
     * Applies one mutation's operations in order, as the SDK does, each of which must reach what it changes. A
     * change past a reference stays with the reference instead, since the schema it leads to belongs to every
     * other use too, and can change on its own. There it must reach what it changes too.
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> applyMutation(Map<String, Object> rules, Map<String, Object> mutation) {
        List<?> operations = Json.list(mutation.get("operations"));
        if (operations == null) return (Map<String, Object>) apply(rules, null);
        Object result = rules;
        for (Object each : operations) {
            Map<String, Object> operation = Json.map(each);
            List<?> path = operation == null ? null : Json.list(operation.get("path"));
            List<?> owner = path == null ? null : pastReference(result, path);
            Object applied = each;
            // An operation the SDK refuses, or one with no list for a path, says why when the SDK applies it.
            boolean checked = operation != null && path != null && OPERATIONS.contains(operation.get("op"));
            if (owner == null && checked && !operationReaches(result, (String) operation.get("op"), path)) {
                throw new IllegalArgumentException("Mutation " + Json.stringify(mutation.get("key")) + " cannot apply "
                    + operation.get("op") + " at " + Json.stringify(path) + ", which reaches nothing");
            }
            if (owner != null) {
                Map<String, Object> reference = Json.map(valueAt(result, owner));
                Map<String, Object> change = new LinkedHashMap<>(operation);
                change.put("path", new ArrayList<>(path.subList(owner.size(), path.size())));
                List<Object> overrides = new ArrayList<>();
                if (reference.get(OVERRIDES) instanceof List) overrides.addAll((List<?>) reference.get(OVERRIDES));
                Map<String, Object> override = new LinkedHashMap<>();
                override.put("key", mutation.get("key"));
                override.put("conditions", "*");
                override.put("operations", new ArrayList<>(List.of(change)));
                overrides.add(override);
                Map<String, Object> value = new LinkedHashMap<>(reference);
                value.put(OVERRIDES, overrides);
                if (owner.isEmpty()) {
                    result = value;
                    continue;
                }
                Map<String, Object> set = new LinkedHashMap<>();
                set.put("op", "set");
                set.put("path", new ArrayList<>(owner));
                set.put("value", value);
                applied = set;
            }
            result = apply(result, List.of(applied));
        }
        return (Map<String, Object>) result;
    }

    /** A node's rules with the mutations an id names applied in order, without {@code mutations}, the same object for the same id. */
    static Map<String, Object> mutatedRules(Map<String, Object> node, String id, Resolver resolve) {
        return resolve.mutated(node, id, () -> {
            List<Map<String, Object>> mutations = mutationsOf(node);
            Map<String, Object> rules = new LinkedHashMap<>(node);
            rules.remove("mutations");
            for (int index : matchedOf(id)) rules = applyMutation(rules, mutations.get(index));
            return rules;
        });
    }

    private static final class Variant {
        final Validator validate;
        final Map<String, Object> rules;
        final List<Integer> matched;
        /** Why the mutations cannot be applied, when they cannot. */
        final RuntimeException failure;

        Variant(Validator validate, Map<String, Object> rules, List<Integer> matched) {
            this.validate = validate;
            this.rules = rules;
            this.matched = matched;
            this.failure = null;
        }

        Variant(RuntimeException failure) {
            this.validate = null;
            this.rules = null;
            this.matched = List.of();
            this.failure = failure;
        }
    }

    /**
     * How many combinations of matching mutations a node keeps, since values choose them and their
     * number doubles with each mutation. Another one starts again, and shares the validators of every
     * field its mutations leave alone.
     */
    static final int MAX_COMBINATIONS = 256;

    /**
     * A node whose rules change under conditions: each value is validated against the node with every
     * mutation whose conditions match applied, in order. Each combination of matches compiles once while
     * the node keeps it. An issue whose rule a matching mutation set or changed names the last such
     * mutation.
     */
    private static Validator compileMutations(Map<String, Object> node, Resolver resolve) {
        List<Map<String, Object>> mutations = mutationsOf(node);
        Map<String, Variant> variants = new ConcurrentHashMap<>();
        Map<Object, Boolean> written = NewNodes.nodesOf(node);
        return (value, run, at) -> {
            String id = matchingMutations(node, mutations, value, run.match);
            Variant variant = variants.get(id);
            if (variant == null) {
                try {
                    Map<String, Object> rules = mutatedRules(node, id, resolve);
                    Resolver own = new NewNodes(resolve, written);
                    variant = new Variant(compileNode(rules, own), rules, matchedOf(id));
                } catch (RuntimeException failure) {
                    variant = new Variant(failure);
                }
                if (variants.size() >= MAX_COMBINATIONS) variants.clear();
                variants.put(id, variant);
            }
            if (variant.validate == null) {
                // Operations the SDK refuses fail closed: no value can be shown to meet rules nobody can read.
                resolve.mutationFailed(run.schema, variant.failure);
                report(run, at, "refineError", new LinkedHashMap<>());
                return;
            }
            int start = run.issues.size();
            variant.validate.validate(value, run, at);
            if (variant.matched.isEmpty()) return;
            for (int position = start; position < run.issues.size(); position++) {
                SchemaIssue issue = run.issues.get(position);
                // A mutation inside the node applies last, so its claim stands.
                if (issue.getMutation() != null) continue;
                List<Object> relative = issue.getPath().subList(Math.min(at.pathLength(), issue.getPath().size()), issue.getPath().size());
                // An `issues` entry is claimed by the node's `issues`, which no rule's place says.
                List<Object> rule = new ArrayList<>();
                boolean refine = issue.getCode().equals("refine");
                boolean whole = !refine && ruleOf(variant.rules, relative, issue, resolve, rule);
                for (int index = variant.matched.size() - 1; index >= 0; index--) {
                    Map<String, Object> mutation = mutations.get(variant.matched.get(index));
                    if (setsRule(mutation, issue, rule, whole)) {
                        run.issues.set(position, issue.withMutation(Json.string(mutation.get("key"))));
                        break;
                    }
                }
            }
        };
    }

    /** Whether a mutation set or changed the rule an issue reports, or, for an issue entry, the node's {@code issues}. */
    private static boolean setsRule(Map<String, Object> mutation, SchemaIssue issue, List<Object> rule, boolean whole) {
        if (!(mutation.get("operations") instanceof List)) return false;
        for (Object each : (List<?>) mutation.get("operations")) {
            Map<String, Object> operation = Json.map(each);
            List<?> path = operation == null ? null : Json.list(operation.get("path"));
            if (path == null) continue;
            boolean sets = issue.getCode().equals("refine") ? path.contains("issues") : reaches(path, rule, whole);
            if (sets && asksFor(operation, rule, issue)) return true;
        }
        return false;
    }

    // Issue entries

    /** Whether {@code inner}, a path relative to an object, is {@code outer} or a path inside it. */
    private static boolean atOrInside(List<Object> inner, List<String> outer) {
        if (inner.size() < outer.size()) return false;
        for (int index = 0; index < outer.size(); index++) {
            if (!String.valueOf(inner.get(index)).equals(outer.get(index))) return false;
        }
        return true;
    }

    /**
     * An entry's {@code params} for its message: each literal as written, and each read answered, an
     * {@code input} from the value at the entry's node. One with no value is left out, so the message
     * fills it with nothing.
     */
    private static Map<String, Object> entryParams(Map<String, Object> params, Object value, Keywords.Reader read) {
        Map<String, Object> resolved = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : params.entrySet()) {
            if (entry.getKey().equals("refine") || entry.getKey().equals("title")) continue;
            Object param = entry.getValue();
            Object found = param instanceof Map ? Keywords.readSource(Json.map(param), read, value) : param;
            if (found != ConditionReader.ABSENT) resolved.put(entry.getKey(), found);
        }
        return resolved;
    }

    /**
     * An object's {@code issues}: after its own rules, each entry whose conditions match reports its
     * issue at its path, with that field's title and the messages around it. An entry waits while an
     * issue of shape sits at or inside its path, or anywhere in the object for an entry without one, as
     * a check in code does, or at or inside a field its conditions read, whose value it could not trust.
     */
    private static Validator compileIssues(Map<String, Object> node, Validator rules, Resolver resolve) {
        List<?> entries = (List<?>) node.get("issues");
        List<List<List<String>>> waits = new ArrayList<>();
        for (Object item : entries) {
            Map<String, Object> entry = Json.map(item);
            List<List<String>> own = new ArrayList<>();
            String ownPath = entry == null ? null : Json.string(entry.get("path"));
            own.add(ownPath == null || ownPath.isEmpty() ? List.of() : Arrays.asList(ownPath.split("\\.", -1)));
            if (entry != null) inputsOf(entry.get("conditions"), read -> own.add(Arrays.asList(read.split("\\.", -1))));
            waits.add(own);
        }
        return (value, run, at) -> {
            int before = run.shapes.size();
            rules.validate(value, run, at);
            if (!(value instanceof Map)) return;
            if (run.entriesAbove >= 0 && at.pathLength() >= run.entriesAbove) return;
            List<List<Object>> found = new ArrayList<>();
            for (List<Object> path : run.shapes.subList(before, run.shapes.size())) {
                found.add(path.subList(Math.min(at.pathLength(), path.size()), path.size()));
            }
            // `input` reads the value at this node, as a mutation's conditions do.
            ConditionReader input = inputReader(value);
            for (int entryIndex = 0; entryIndex < entries.size(); entryIndex++) {
                Map<String, Object> entry = Json.map(entries.get(entryIndex));
                if (entry == null) continue;
                List<List<String>> wait = waits.get(entryIndex);
                if (found.stream().anyMatch(path -> wait.stream().anyMatch(scope -> atOrInside(path, scope)))) continue;
                if (!run.match.match(entry.get("conditions"), input)) continue;
                // The entry's own path, split once when compiled.
                List<String> parts = wait.get(0);
                if (run.reading != null && run.reading.excludes(node, parts, value)) continue;
                List<Messages.Scope> scopes = new ArrayList<>(at.scopes);
                Object field = node;
                Object held = value;
                for (int index = 0; index < parts.size(); index++) {
                    Map<String, Object> resolved = resolveNode(field, resolve, held);
                    Map<String, Object> properties = resolved == null ? null : Json.map(resolved.get("properties"));
                    field = properties != null ? properties.get(parts.get(index)) : null;
                    held = Json.get(held, parts.get(index));
                    ownScopes(field, at.mpathLength() + index + 1, resolve, scopes);
                }
                List<Object> issuePath = new ArrayList<>(at.path());
                issuePath.addAll(parts);
                List<String> mpath = new ArrayList<>(at.mpath());
                mpath.addAll(parts);
                Position target = new Position(issuePath, mpath, scopes, parts.isEmpty() ? at.title : titleOf(field, resolve),
                    Json.string(entry.get("message")));
                // An entry about the node itself is titled, and names its key, as the node's rules are.
                if (parts.isEmpty()) {
                    target.listTitle = at.listTitle;
                    target.valueKey = at.valueKey;
                }
                // The entry's own params, read only now that it reports, never over `refine` or `title`.
                Map<String, Object> params = entry.get("params") instanceof Map
                    ? entryParams(Json.map(entry.get("params")), value, run.read() != null ? run.read() : source -> ConditionReader.ABSENT)
                    : new LinkedHashMap<>();
                params.put("refine", entry.get("key"));
                report(run, target, "refine", params);
            }
        };
    }

    // Keywords this release reads

    /**
     * The keys a delivered node may hold in this release: the keywords this package reads, and what sits
     * beside them. Datafiles carry no authoring keys, so any other key is a keyword from a newer release.
     */
    private static final Set<String> KNOWN_KEYS = new HashSet<>(Arrays.asList("type", "schema", "oneOf", "format", "enum",
        "const", "minimum", "maximum", "exclusiveMinimum", "exclusiveMaximum", "multipleOf", "minLength", "maxLength",
        "pattern", "items", "minItems", "maxItems", "uniqueItems", "properties", "required", "dependentRequired",
        "additionalProperties", "excluded", "blank", "trim", "messages", "annotations", "mutations", "issues", "hash",
        OVERRIDES));

    /** The keywords that hold a list, so anything else in one is from a newer release, such as a read. */
    private static final List<String> LIST_KEYWORDS = Arrays.asList("required", "oneOf", "mutations", "issues");

    /** The values each keyword that says how a field is read can hold. */
    private static final Map<String, List<Object>> READING_KEYWORDS = new LinkedHashMap<>();

    static {
        READING_KEYWORDS.put("excluded", Arrays.asList(true, false));
        READING_KEYWORDS.put("trim", Arrays.asList(true, false));
        READING_KEYWORDS.put("blank", Arrays.asList("absent", "value"));
    }

    /**
     * A keyword that holds a list, {@code dependentRequired}, whose fields each do, or one that says
     * how a field is read, when it holds anything else.
     */
    private static String unknownShape(Map<String, Object> node) {
        for (String keyword : LIST_KEYWORDS) {
            if (node.containsKey(keyword) && !(node.get(keyword) instanceof List)) return keyword;
        }
        for (Map.Entry<String, List<Object>> entry : READING_KEYWORDS.entrySet()) {
            if (node.containsKey(entry.getKey()) && !entry.getValue().contains(node.get(entry.getKey()))) return entry.getKey();
        }
        if (!node.containsKey("dependentRequired")) return null;
        if (!(node.get("dependentRequired") instanceof Map)) return "dependentRequired";
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) node.get("dependentRequired")).entrySet()) {
            if (!(entry.getValue() instanceof List)) return "dependentRequired." + entry.getKey();
        }
        return null;
    }

    /**
     * What a node holds that this release cannot read, a key or a {@code format}, as the keyword and
     * the format, or null. Keys under {@code annotations} and {@code messages} are not keywords, so a
     * newer annotation never fails a schema.
     */
    private static String[] unsupportedKeyword(Map<String, Object> node) {
        for (String key : node.keySet()) if (!KNOWN_KEYS.contains(key)) return new String[] {key, null};
        String read = unknownShape(node);
        if (read == null) read = Keywords.unsupportedRead(node);
        if (read != null) return new String[] {read, null};
        if (node.containsKey("format") && !Formats.NAMES.contains(node.get("format"))) {
            return new String[] {"format", String.valueOf(node.get("format"))};
        }
        return null;
    }

    /**
     * Compiles a schema node into a validator, with its messages and title in scope. Mutations and issue
     * entries whose conditions hold a construct the SDK does not know would not match, so a rule that tightens
     * what the node accepts would let through what it refuses: the node fails closed instead.
     */
    static Validator compileNode(Object value, Resolver resolve) {
        Validator known = compileKnownNode(value, resolve);
        Map<String, Object> node = Json.map(value);
        if (node == null || !(hasEntries(node.get("mutations")) || hasEntries(node.get("issues")))) return known;
        // Validators are shared between threads, so the answer is published whole: null until asked, empty for none.
        AtomicReference<Optional<String>> found = new AtomicReference<>();
        return (input, run, at) -> {
            Optional<String> unsupported = found.get();
            if (unsupported == null) {
                String construct = null;
                for (String list : new String[] {"mutations", "issues"}) {
                    if (!(node.get(list) instanceof List)) continue;
                    for (Object entry : (List<?>) node.get(list)) {
                        if (entry instanceof Map) construct = resolve.unsupportedCondition(((Map<?, ?>) entry).get("conditions"));
                        if (construct != null) break;
                    }
                    if (construct != null) break;
                }
                unsupported = Optional.ofNullable(construct);
                found.set(unsupported);
            }
            if (!unsupported.isPresent()) {
                known.validate(input, run, at);
                return;
            }
            resolve.conditionsUnsupported(run.schema, unsupported.get());
            report(run, at, "refineError", new LinkedHashMap<>());
        };
    }

    private static boolean hasEntries(Object list) {
        return list instanceof List && !((List<?>) list).isEmpty();
    }

    private static Validator compileKnownNode(Object value, Resolver resolve) {
        Map<String, Object> node = Json.map(value);
        if (node == null) return Validator.NONE;
        // A keyword from a newer release fails the node closed, rather than letting through what its rule would refuse.
        String[] unsupported = unsupportedKeyword(node);
        if (unsupported != null) {
            return (input, run, at) -> {
                resolve.keywordUnsupported(run.schema, unsupported[0], unsupported[1]);
                report(run, at, "refineError", new LinkedHashMap<>());
            };
        }
        if (hasMutations(node)) return compileMutations(node, resolve);
        Validator own = compileRules(node, resolve);
        Validator rules = node.get("issues") instanceof List && !((List<?>) node.get("issues")).isEmpty()
            ? compileIssues(node, own, resolve) : own;
        Map<String, Object> messages = Json.map(node.get("messages"));
        String title = ownTitle(Json.map(node.get("annotations")));
        if (messages == null && title == null) return rules;
        ScopesWith cache = new ScopesWith(messages);
        return (input, run, at) -> {
            // The node's messages and title are on the position while its rules run, and the old ones back
            // after, since nothing keeps a position once the walk below it returns.
            List<Messages.Scope> scopes = at.scopes;
            String above = at.title;
            if (messages != null) at.scopes = cache.over(scopes, at.mpathLength());
            // A reference's own title wins over the title of the schema it references.
            if (above == null) at.title = title;
            rules.validate(input, run, at);
            at.scopes = scopes;
            at.title = above;
        };
    }

    /**
     * The scopes a node with messages puts on a position, over those above it, kept from the call before while the
     * scopes above and the depth are the same, as they are for every field and row of a walk.
     */
    private static final class ScopesWith {
        private static final class Made {
            final List<Messages.Scope> above;
            final int depth;
            final List<Messages.Scope> scopes;

            Made(List<Messages.Scope> above, int depth, List<Messages.Scope> scopes) {
                this.above = above;
                this.depth = depth;
                this.scopes = scopes;
            }
        }

        private final Map<String, Object> messages;
        private volatile Made last;

        ScopesWith(Map<String, Object> messages) {
            this.messages = messages;
        }

        List<Messages.Scope> over(List<Messages.Scope> above, int depth) {
            Made made = last;
            if (made != null && made.above == above && made.depth == depth) return made.scopes;
            List<Messages.Scope> scopes = new ArrayList<>(above);
            scopes.add(new Messages.Scope(messages, depth));
            last = new Made(above, depth, scopes);
            return scopes;
        }
    }

    static <T> List<T> append(List<T> list, T item) {
        List<T> copy = new ArrayList<>(list.size() + 1);
        copy.addAll(list);
        copy.add(item);
        return copy;
    }
}

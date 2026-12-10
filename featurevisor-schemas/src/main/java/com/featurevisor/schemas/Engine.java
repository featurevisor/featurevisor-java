package com.featurevisor.schemas;

import com.featurevisor.sdk.CompareVersions;
import com.featurevisor.sdk.ConditionReader;
import com.featurevisor.sdk.Conditions;
import com.featurevisor.sdk.VariableMutations;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** Compiles schema nodes, as the datafile holds them, into validators: the port of the JavaScript package's engine. */
final class Engine {
    private Engine() {}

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
        if (SHAPE_CODES.contains(code)) run.shapes.add(at.path);
        if (run.trial) return;
        // The field's title, so a message can say `{title} is required`.
        if (at.title != null) {
            params = new LinkedHashMap<>(params);
            params.put("title", at.title);
        }
        String message = Messages.choose(code, params, at.path, at, run.sources, ownMessage);
        run.issues.add(new SchemaIssue(message, new ArrayList<>(at.path), code, params, run.schema, null));
    }

    /**
     * Hands each issue from an index on to the instance's message translator, the last step of
     * its wording, once mutations have named their issues, so a translator sees {@code mutation}.
     */
    static void translate(Run run, int from) {
        if (run.translate == null) return;
        for (int index = from; index < run.issues.size(); index++) {
            SchemaIssue issue = run.issues.get(index);
            String translated = run.translate.translate(issue, run.sources.info);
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

    static Map<String, Object> params(Object... pairs) {
        Map<String, Object> params = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) params.put((String) pairs[index], pairs[index + 1]);
        return params;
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
        Map<String, Object> referenced = annotationsOf(resolve.node(schema), resolve, seen);
        if (referenced != null && own != null) {
            Map<String, Object> merged = new LinkedHashMap<>(referenced);
            merged.putAll(own);
            return merged;
        }
        return own != null ? own : referenced;
    }

    /** A node's {@code title} annotation, through the schema it references. */
    static String titleOf(Object node, Resolver resolve) {
        Map<String, Object> annotations = annotationsOf(node, resolve);
        return annotations == null ? null : Json.string(annotations.get("title"));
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
        if (schema != null && seen.add(schema)) {
            ownScopes(resolve.node(schema), base, resolve, scopes, seen);
        }
        return scopes;
    }

    /** The node a reference resolves to, through any chain of references. */
    static Map<String, Object> resolveNode(Object node, Resolver resolve) {
        // Only a reference needs to remember where it has been.
        Set<String> seen = null;
        Object current = node;
        while (true) {
            Map<String, Object> map = Json.map(current);
            if (map == null) return null;
            String schema = Json.string(map.get("schema"));
            if (schema == null) return map;
            if (seen == null) seen = new HashSet<>();
            if (!seen.add(schema)) return null;
            current = resolve.node(schema);
        }
    }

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

    /** The branches a {@code oneOf} selects by the kind of the value, kept until a branch's reference resolves to another schema. */
    private static final class OneOfSelect {
        final List<Map<String, Object>> nodes;
        /** The branch each kind of value selects, or null when the branches do not tell their values apart by kind. */
        final Map<String, Integer> select;

        OneOfSelect(List<Map<String, Object>> nodes, Map<String, Integer> select) {
            this.nodes = nodes;
            this.select = select;
        }
    }

    private static Validator compileOneOf(Map<String, Object> node, Resolver resolve) {
        if (isConstList(node, resolve)) return compileConstList(node, resolve);
        List<?> branchNodes = (List<?>) node.get("oneOf");
        List<Validator> branches = new ArrayList<>();
        for (Object branch : branchNodes) branches.add(compileNode(branch, resolve));
        OneOfSelect[] cached = new OneOfSelect[1];

        return (value, run, at) -> {
            List<Map<String, Object>> nodes = new ArrayList<>();
            for (Object branch : branchNodes) nodes.add(resolveNode(branch, resolve));
            OneOfSelect current = cached[0];
            if (current == null || !sameNodes(current.nodes, nodes)) {
                // The branches are disjoint when no kind of value is taken by two of them, so a kind selects its branch.
                Map<String, Integer> select = new HashMap<>();
                for (int index = 0; select != null && index < nodes.size(); index++) {
                    Set<String> kinds = nodes.get(index) == null ? null : branchKinds(nodes.get(index));
                    if (kinds == null) select = null;
                    else for (String kind : kinds) {
                        if (select.putIfAbsent(kind, index) != null) { select = null; break; }
                    }
                }
                current = new OneOfSelect(nodes, select);
                cached[0] = current;
            }

            if (current.select != null) {
                // The value's type selects a branch, whose own issues are the ones reported.
                Integer selected = current.select.get(Json.kindOf(value));
                if (selected == null) report(run, at, "oneOf", params("matches", 0));
                else branches.get(selected).validate(value, run, at);
                return;
            }

            int matches = 0;
            for (Validator branch : branches) {
                Run trial = run.trial();
                branch.validate(value, trial, at);
                if (!trial.failed) matches++;
            }
            if (matches != 1) report(run, at, "oneOf", params("matches", matches));
        };
    }

    private static boolean sameNodes(List<Map<String, Object>> first, List<Map<String, Object>> second) {
        for (int index = 0; index < first.size(); index++) if (first.get(index) != second.get(index)) return false;
        return true;
    }

    private static Integer integerKeyword(Map<String, Object> node, String key) {
        Object value = node.get(key);
        return value instanceof Number ? (int) Math.min(Integer.MAX_VALUE, Json.number(value)) : null;
    }

    private static Validator compileString(Map<String, Object> node, Resolver resolve) {
        Object minLength = node.get("minLength") instanceof Number ? node.get("minLength") : null;
        Object maxLength = node.get("maxLength") instanceof Number ? node.get("maxLength") : null;
        Object format = node.get("format");
        String source = Json.string(node.get("pattern"));
        Pattern pattern = source == null ? null : Patterns.compile(source);

        return (value, run, at) -> {
            String text = (String) value;
            if ("date-time".equals(format) && Conditions.getPortableTimestamp(text) == null) {
                report(run, at, "format", params("format", format));
            } else if ("semver".equals(format) && !CompareVersions.isValidVersion(text)) {
                report(run, at, "format", params("format", format));
            }
            if (minLength != null || maxLength != null) {
                int length = Json.codePointLength(text);
                if (minLength != null && length < Json.number(minLength)) {
                    report(run, at, "minLength", params("minLength", minLength, "length", length));
                }
                if (maxLength != null && length > Json.number(maxLength)) {
                    report(run, at, "maxLength", params("maxLength", maxLength, "length", length));
                }
            }
            if (source != null) {
                if (pattern == null) {
                    // A pattern Java cannot compile fails closed, since no value can be shown to match it.
                    resolve.unsupportedPattern(source);
                    report(run, at, "pattern", params("pattern", source));
                } else if (!pattern.matcher(text).find()) {
                    report(run, at, "pattern", params("pattern", source));
                }
            }
        };
    }

    private static Validator compileNumber(Map<String, Object> node) {
        Object minimum = node.get("minimum") instanceof Number ? node.get("minimum") : null;
        Object maximum = node.get("maximum") instanceof Number ? node.get("maximum") : null;
        return (value, run, at) -> {
            double number = Json.number(value);
            if (minimum != null && number < Json.number(minimum)) report(run, at, "minimum", params("minimum", minimum, "value", value));
            if (maximum != null && number > Json.number(maximum)) report(run, at, "maximum", params("maximum", maximum, "value", value));
        };
    }

    private static Validator compileArray(Map<String, Object> node, Resolver resolve) {
        Object minItems = node.get("minItems") instanceof Number ? node.get("minItems") : null;
        Object maxItems = node.get("maxItems") instanceof Number ? node.get("maxItems") : null;
        Validator items = node.containsKey("items") ? compileNode(node.get("items"), resolve) : null;
        boolean unique = Boolean.TRUE.equals(node.get("uniqueItems"));
        return (value, run, at) -> {
            List<?> list = (List<?>) value;
            if (minItems != null && list.size() < Json.number(minItems)) {
                report(run, at, "minItems", params("minItems", minItems, "count", list.size()));
            }
            if (maxItems != null && list.size() > Json.number(maxItems)) {
                report(run, at, "maxItems", params("maxItems", maxItems, "count", list.size()));
            }
            if (unique) {
                outer:
                for (int index = 1; index < list.size(); index++) {
                    for (int earlier = 0; earlier < index; earlier++) {
                        if (Json.same(list.get(earlier), list.get(index))) {
                            report(run, at, "uniqueItems", params("index", index));
                            break outer;
                        }
                    }
                }
            }
            List<String> mpath = append(at.mpath, "[]");
            for (int index = 0; index < list.size(); index++) {
                Position item = new Position(append(at.path, index), mpath, at.scopes, null);
                if (items != null) items.validate(list.get(index), run, item);
                else if (!(list.get(index) instanceof String)) {
                    // An array without `items` holds strings only.
                    report(run, item, "type", params("type", "string", "received", Json.kindOf(list.get(index))));
                }
            }
        };
    }

    private static Validator compileObject(Map<String, Object> node, Resolver resolve) {
        Map<String, Object> properties = Json.map(node.get("properties"));
        Map<String, Validator> compiled = new LinkedHashMap<>();
        if (properties != null) {
            for (Map.Entry<String, Object> entry : properties.entrySet()) {
                compiled.put(entry.getKey(), compileNode(entry.getValue(), resolve));
            }
        }
        List<String> required = new ArrayList<>();
        if (node.get("required") instanceof List) {
            for (Object key : (List<?>) node.get("required")) if (key instanceof String) required.add((String) key);
        }
        boolean hasAdditional = node.containsKey("additionalProperties");
        Object additional = node.get("additionalProperties");
        Validator compiledAdditional = additional instanceof Map ? compileNode(additional, resolve) : null;
        // Anything but `true` or a schema, `false` included, takes no key beyond `properties`.
        boolean closed = hasAdditional && !Boolean.TRUE.equals(additional) && compiledAdditional == null;

        return (value, run, at) -> {
            Map<?, ?> object = (Map<?, ?>) value;

            // Each key `required` lists must be there, whatever `properties` holds.
            for (String key : required) {
                if (object.containsKey(key)) continue;
                // A missing key's issue is at the key, worded by the messages for that field, with its title.
                report(run, missingField(append(at.path, key), append(at.mpath, key), at.scopes,
                    properties == null ? null : properties.get(key), resolve), "required", params("key", key));
            }

            for (Map.Entry<?, ?> entry : object.entrySet()) {
                String key = String.valueOf(entry.getKey());
                Object child = entry.getValue();
                Validator property = compiled.get(key);
                if (property != null) {
                    property.validate(child, run, new Position(append(at.path, key), append(at.mpath, key), at.scopes, null));
                } else if (Boolean.TRUE.equals(additional)) {
                    continue;
                } else if (compiledAdditional != null) {
                    compiledAdditional.validate(child, run, new Position(append(at.path, key), append(at.mpath, "*"), at.scopes, null));
                } else if (properties != null || closed) {
                    // An extra key has no field of its own, so the object that rejects it words its issue, without a title.
                    report(run, new Position(append(at.path, key), at.mpath, at.scopes, null),
                        "additionalProperties", params("key", key));
                } else if (!Json.isPrimitive(child)) {
                    // Without `properties` or `additionalProperties`, an object is flat.
                    report(run, new Position(append(at.path, key), at.mpath, at.scopes, null),
                        "type", params("type", "primitive", "received", Json.kindOf(child)));
                }
            }
        };
    }

    private static boolean typeMatches(String type, Object value) {
        switch (type) {
            case "string": return value instanceof String;
            case "integer": return Json.isInteger(value);
            case "number": return Json.isFiniteNumber(value);
            case "boolean": return value instanceof Boolean;
            case "array": return value instanceof List;
            case "object": return value instanceof Map;
            default: return true;
        }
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
                if (run.depth >= MAX_REFERENCE_DEPTH) {
                    resolve.referenceTooDeep(run.schema);
                    report(run, at, "refineError", new LinkedHashMap<>());
                    return;
                }
                Resolver.Resolved target = resolve.resolve(reference);
                if (target == null) {
                    report(run, at, "schemaNotFound", params("schema", reference));
                    return;
                }
                run.depth++;
                try {
                    target.validate.validate(value, run, at);
                } finally {
                    run.depth--;
                }
            };
        }

        if (node.get("oneOf") instanceof List) return compileOneOf(node, resolve);

        // A listed timestamp must still be one, so its typed rules run after the value matches.
        Validator typed = "date-time".equals(node.get("format")) ? compileTyped(node, resolve) : null;

        if (node.containsKey("const")) {
            Object constant = node.get("const");
            return (value, run, at) -> {
                if (!Json.same(value, constant)) report(run, at, "const", params("const", constant));
                else if (typed != null) typed.validate(value, run, at);
            };
        }

        if (node.get("enum") instanceof List) {
            List<?> options = (List<?>) node.get("enum");
            return (value, run, at) -> {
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
            };
        }

        return compileTyped(node, resolve);
    }

    /** A node's rules by its type: the type itself, then the keywords that type takes. */
    private static Validator compileTyped(Map<String, Object> node, Resolver resolve) {
        String type = Json.string(node.get("type"));
        // A type it does not know, such as `null` or any other name, fails every value.
        boolean typed = node.containsKey("type");
        boolean known = type != null && List.of("string", "integer", "number", "boolean", "array", "object").contains(type);
        // With a type, only its own keywords can apply, so only they are compiled.
        Validator string = type == null || type.equals("string") ? compileString(node, resolve) : null;
        Validator number = type == null || type.equals("integer") || type.equals("number") ? compileNumber(node) : null;
        Validator array = type == null || type.equals("array") ? compileArray(node, resolve) : null;
        Validator object = type == null || type.equals("object") ? compileObject(node, resolve) : null;

        return (value, run, at) -> {
            if (typed && (!known || !typeMatches(type, value))) {
                report(run, at, "type", params("type", node.get("type"), "received", Json.kindOf(value)));
                return;
            }
            if (value instanceof String) { if (string != null) string.validate(value, run, at); }
            else if (value instanceof Number) { if (number != null) number.validate(value, run, at); }
            else if (value instanceof List) { if (array != null) array.validate(value, run, at); }
            else if (value instanceof Map) { if (object != null) object.validate(value, run, at); }
        };
    }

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

    /**
     * Where the rule an issue reports sits in a node's rules, such as
     * {@code properties.taxId.pattern}, and whether the walk reached it, which it
     * does not through a reference or a {@code oneOf}.
     */
    private static boolean ruleOf(Object rules, List<Object> path, String code, List<Object> at) {
        // A missing or an extra key is a rule of the object around it.
        boolean parent = code.equals("required") || code.equals("additionalProperties");
        List<Object> steps = parent ? path.subList(0, path.size() - 1) : path;
        Object current = rules;
        for (Object step : steps) {
            Map<String, Object> node = Json.map(current);
            Map<String, Object> properties = node == null ? null : Json.map(node.get("properties"));
            if (step instanceof String && properties != null && properties.containsKey(step)) {
                at.add("properties");
                at.add(step);
                current = properties.get(step);
            } else if (step instanceof Integer && node != null && node.get("items") instanceof Map) {
                at.add("items");
                current = node.get("items");
            } else if (node != null && node.get("additionalProperties") instanceof Map) {
                at.add("additionalProperties");
                current = node.get("additionalProperties");
            } else {
                return false;
            }
        }
        if (code.equals("required")) at.add("required");
        else if (code.equals("additionalProperties")) {
            at.add("properties");
            at.add(path.get(path.size() - 1));
        } else at.add(code);
        return true;
    }

    /** Whether an operation's path reaches a rule, as a prefix of it or, when the rule was reached, beyond it. */
    private static boolean reaches(List<?> operation, List<Object> rule, boolean whole) {
        for (int index = 0; index < Math.min(operation.size(), rule.size()); index++) {
            Object part = operation.get(index);
            // A selector picks an item by its fields, as any item can.
            if (part instanceof Map) continue;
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
        return matchingMutations(mutationsOf(node), value, match);
    }

    /** Which of the mutations, a node's read once when it compiles, match the value at it. */
    private static String matchingMutations(List<Map<String, Object>> mutations, Object value, Matcher match) {
        ConditionReader input = inputReader(value);
        StringBuilder id = new StringBuilder();
        for (int index = 0; index < mutations.size(); index++) {
            if (match.match(mutations.get(index).get("conditions"), input)) id.append(index).append(',');
        }
        return id.toString();
    }

    /** The indexes of the mutations an id such as {@code 0,2,} names, in order. */
    private static List<Integer> matchedOf(String id) {
        List<Integer> matched = new ArrayList<>();
        for (String index : id.split(",")) if (!index.isEmpty()) matched.add(Integer.parseInt(index));
        return matched;
    }

    /** A node's rules with the mutations an id names applied in order, without {@code mutations}, the same object for the same id. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> mutatedRules(Map<String, Object> node, String id, Resolver resolve) {
        return resolve.mutated(node, id, () -> {
            List<Map<String, Object>> mutations = mutationsOf(node);
            Object rules = new LinkedHashMap<>(node);
            ((Map<String, Object>) rules).remove("mutations");
            for (int index : matchedOf(id)) {
                Object operations = mutations.get(index).get("operations");
                rules = VariableMutations.applyVariableOperations(rules, operations instanceof List ? (List<?>) operations : null);
            }
            return (Map<String, Object>) rules;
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
     * A node whose rules change under conditions: each value is validated against
     * the node with every mutation whose conditions match applied, in order. Each
     * combination of matches compiles once and is kept for the node. An issue whose
     * rule a matching mutation set or changed names the last such mutation.
     */
    private static Validator compileMutations(Map<String, Object> node, Resolver resolve) {
        List<Map<String, Object>> mutations = mutationsOf(node);
        Map<String, Variant> variants = new ConcurrentHashMap<>();
        return (value, run, at) -> {
            String id = matchingMutations(mutations, value, run.match);
            Variant variant = variants.get(id);
            if (variant == null) {
                try {
                    Map<String, Object> rules = mutatedRules(node, id, resolve);
                    variant = new Variant(compileNode(rules, resolve), rules, matchedOf(id));
                } catch (RuntimeException failure) {
                    variant = new Variant(failure);
                }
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
                List<Object> relative = issue.getPath().subList(Math.min(at.path.size(), issue.getPath().size()), issue.getPath().size());
                // An `issues` entry is claimed by the node's `issues`, which no rule's place says.
                List<Object> rule = new ArrayList<>();
                boolean whole = !issue.getCode().equals("refine") && ruleOf(variant.rules, relative, issue.getCode(), rule);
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
        for (Object operation : (List<?>) mutation.get("operations")) {
            List<?> path = Json.list(Json.get(operation, "path"));
            if (path == null) continue;
            if (issue.getCode().equals("refine") ? path.contains("issues") : reaches(path, rule, whole)) return true;
        }
        return false;
    }

    /** Whether {@code inner}, a path relative to an object, is {@code outer} or a path inside it. */
    private static boolean atOrInside(List<Object> inner, List<String> outer) {
        if (inner.size() < outer.size()) return false;
        for (int index = 0; index < outer.size(); index++) {
            if (!String.valueOf(inner.get(index)).equals(outer.get(index))) return false;
        }
        return true;
    }

    /**
     * An object's {@code issues}: after its own rules, each entry whose conditions
     * match reports its issue at its path, with that field's title and the messages
     * around it. An entry waits while an issue of shape sits at or inside its path,
     * or anywhere in the object for an entry without one, as a check in code does,
     * or at or inside a field its conditions read.
     */
    private static Validator compileIssues(Map<String, Object> node, Validator rules, Resolver resolve) {
        List<?> entries = (List<?>) node.get("issues");
        List<List<List<String>>> waits = new ArrayList<>();
        for (Object item : entries) {
            Map<String, Object> entry = Json.map(item);
            List<List<String>> own = new ArrayList<>();
            String ownPath = entry == null ? null : Json.string(entry.get("path"));
            own.add(ownPath == null || ownPath.isEmpty() ? List.of() : Arrays.asList(ownPath.split("\\.", -1)));
            if (entry != null) {
                Views.inputsOf(entry.get("conditions"), read -> own.add(Arrays.asList(read.split("\\.", -1))));
            }
            waits.add(own);
        }
        return (value, run, at) -> {
            int before = run.shapes.size();
            rules.validate(value, run, at);
            if (!(value instanceof Map)) return;
            List<List<Object>> found = new ArrayList<>();
            for (List<Object> path : run.shapes.subList(before, run.shapes.size())) {
                found.add(path.subList(Math.min(at.path.size(), path.size()), path.size()));
            }
            ConditionReader input = inputReader(value);
            for (int entryIndex = 0; entryIndex < entries.size(); entryIndex++) {
                Map<String, Object> entry = Json.map(entries.get(entryIndex));
                if (entry == null) continue;
                List<List<String>> wait = waits.get(entryIndex);
                if (found.stream().anyMatch(path -> wait.stream().anyMatch(scope -> atOrInside(path, scope)))) continue;
                if (!run.match.match(entry.get("conditions"), input)) continue;
                // The entry's own path, split once when compiled.
                List<String> parts = wait.get(0);
                List<Messages.Scope> scopes = new ArrayList<>(at.scopes);
                Object field = node;
                for (int index = 0; index < parts.size(); index++) {
                    Map<String, Object> resolved = resolveNode(field, resolve);
                    Map<String, Object> properties = resolved == null ? null : Json.map(resolved.get("properties"));
                    field = properties != null ? properties.get(parts.get(index)) : null;
                    ownScopes(field, at.mpath.size() + index + 1, resolve, scopes);
                }
                List<Object> issuePath = new ArrayList<>(at.path);
                issuePath.addAll(parts);
                List<String> mpath = new ArrayList<>(at.mpath);
                mpath.addAll(parts);
                report(run, new Position(issuePath, mpath, scopes, parts.isEmpty() ? at.title : titleOf(field, resolve),
                    Json.string(entry.get("message"))), "refine", params("refine", entry.get("key")));
            }
        };
    }

    /** Compiles a schema node into a validator, with its messages and title in scope. */
    static Validator compileNode(Object value, Resolver resolve) {
        Map<String, Object> node = Json.map(value);
        if (node == null) return Validator.NONE;
        if (hasMutations(node)) return compileMutations(node, resolve);
        Validator own = compileRules(node, resolve);
        Validator rules = node.get("issues") instanceof List && !((List<?>) node.get("issues")).isEmpty()
            ? compileIssues(node, own, resolve) : own;
        Map<String, Object> messages = Json.map(node.get("messages"));
        String title = Json.string(Json.get(node.get("annotations"), "title"));
        if (messages == null && title == null) return rules;
        return (input, run, at) -> {
            List<Messages.Scope> scopes = at.scopes;
            if (messages != null) {
                scopes = new ArrayList<>(at.scopes);
                scopes.add(new Messages.Scope(messages, at.mpath.size()));
            }
            // A reference's own title wins over the title of the schema it references.
            rules.validate(input, run, new Position(at.path, at.mpath, scopes, at.title != null ? at.title : title));
        };
    }

    static <T> List<T> append(List<T> list, T item) {
        List<T> copy = new ArrayList<>(list.size() + 1);
        copy.addAll(list);
        copy.add(item);
        return copy;
    }
}

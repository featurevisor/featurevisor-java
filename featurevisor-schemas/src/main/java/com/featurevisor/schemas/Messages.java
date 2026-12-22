package com.featurevisor.schemas;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** How issues are worded: the form's messages, the schema's, the application's, then the default. */
final class Messages {
    private Messages() {}

    /** Messages from a schema's {@code messages}, for issues below {@code base}, the depth of the node carrying them. */
    static final class Scope {
        final Map<String, Object> messages;
        final int base;

        Scope(Map<String, Object> messages, int base) {
            this.messages = messages;
            this.base = base;
        }
    }

    /**
     * Where an issue's message is looked for: the field's message path, with
     * {@code []} for items and {@code *} for an open object's values, the schema
     * messages around it, the field's title and an issue entry's own message.
     */
    static class Lookup {
        final List<String> mpath;
        final List<Scope> scopes;
        final String title;
        final String own;

        Lookup(List<String> mpath, List<Scope> scopes, String title, String own) {
            this.mpath = mpath;
            this.scopes = scopes;
            this.title = title;
            this.own = own;
        }
    }

    /** What wording an instance and a form bring, for one validation. */
    static final class Sources {
        final Map<String, Object> form;
        final Map<String, Object> app;
        final MessageInfo info;

        Sources(Map<String, Object> form, Map<String, Object> app, MessageInfo info) {
            this.form = form;
            this.app = app;
            this.info = info;
        }
    }

    private static Map<String, Object> navigate(Map<String, Object> messages, List<String> steps, int from) {
        Object node = messages;
        for (int index = from; index < steps.size(); index++) {
            if (!(node instanceof Map)) return null;
            node = ((Map<?, ?>) node).get(steps.get(index));
        }
        return Json.map(node);
    }

    private static String formatParam(Object value) {
        if (value instanceof List) {
            List<String> parts = new ArrayList<>();
            for (Object item : (List<?>) value) parts.add(formatParam(item));
            return String.join(", ", parts);
        }
        if (value instanceof String) return (String) value;
        if (value == null) return "null";
        if (value instanceof Number) return Json.numberText((Number) value);
        if (value instanceof Boolean) return value.toString();
        return Json.stringify(value);
    }

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{|\\}\\}|\\{([^{}]*)\\}");

    /** Fills {@code {name}} from params. Lists are joined with commas, and {@code {{} and {@code }}} write braces. */
    static String fillTemplate(String template, Map<String, Object> params) {
        Matcher matcher = PLACEHOLDER.matcher(template);
        StringBuilder out = new StringBuilder();
        int last = 0;
        while (matcher.find()) {
            out.append(template, last, matcher.start());
            String match = matcher.group();
            if (match.equals("{{")) out.append('{');
            else if (match.equals("}}")) out.append('}');
            else {
                String name = matcher.group(1);
                // A name the params lack fills nothing, as `undefined` does in JavaScript.
                out.append(params.containsKey(name) ? formatParam(params.get(name)) : "");
            }
            last = matcher.end();
        }
        out.append(template, last, template.length());
        return out.toString();
    }

    /** What a message says, or null for a function that answers no text, which the next message then words. */
    private static String apply(Object message, Map<String, Object> params, MessageInfo info) {
        return message instanceof SchemaMessage
            ? ((SchemaMessage) message).format(Collections.unmodifiableMap(params), info)
            : fillTemplate((String) message, params);
    }

    private static String typeName(Object type) {
        switch (String.valueOf(type)) {
            case "string": return "a string";
            case "integer": return "an integer";
            case "number": return "a number";
            case "boolean": return "a boolean";
            case "object": return "an object";
            case "array": return "an array";
            case "primitive": return "a string, number, boolean or null";
            default: return String.valueOf(type);
        }
    }

    private static String subject(List<Object> path) {
        return path.isEmpty() ? "Value" : "Value at " + Json.stringify(Paths.format(path));
    }

    private static String items(Object count) {
        return count instanceof Number && Json.number(count) == 1 ? "item" : "items";
    }

    private static String characters(Object count) {
        return count instanceof Number && Json.number(count) == 1 ? "character" : "characters";
    }

    private static final Map<String, String> FORMATS = Map.of(
        "date", "a date such as 2026-01-31",
        "date-time", "a timestamp such as 2026-01-31T09:00:00Z",
        "semver", "a version such as 1.2.3");

    private static String formatName(Object format) {
        String name = format instanceof String ? FORMATS.get(format) : null;
        return name == null ? "undefined" : name;
    }

    /**
     * The choices an {@code enum} names, or null for none, as for an option source or a list read
     * from a table with no entry: their titles when every one has one, since those are what a person
     * picks from.
     */
    private static String choices(Map<String, Object> params) {
        Object listed = params.get("titles") != null ? params.get("titles") : params.get("options");
        if (!(listed instanceof List) || ((List<?>) listed).isEmpty()) return null;
        List<String> names = new ArrayList<>();
        for (Object option : (List<?>) listed) names.add(option instanceof String ? (String) option : Json.stringify(option));
        return String.join(", ", names);
    }

    /** What a value of each type is to someone filling in a form. */
    private static final Map<String, String> KINDS = Map.of(
        "string", "text", "integer", "a whole number", "number", "a number", "boolean", "yes or no");

    /**
     * The default wording for a field that has a title: what is wrong, in the words of the form it is
     * in. What was found stays in the issue's params, since whoever typed it can see it.
     */
    private static String titledMessage(String title, String code, Map<String, Object> params) {
        switch (code) {
            case "type": {
                Object type = params.get("type");
                String kind = type instanceof String ? KINDS.get(type) : null;
                return kind != null ? title + " must be " + kind + "." : title + " is not valid.";
            }
            case "const":
                // A box that has to be ticked.
                return Boolean.TRUE.equals(params.get("const")) ? title + " is required."
                    : title + " must be " + formatParam(params.get("const")) + ".";
            case "enum":
                return choices(params) != null ? title + " must be one of " + choices(params) + "." : title + " is not one of its choices.";
            case "minimum": return title + " must be at least " + text(params.get("minimum")) + ".";
            case "maximum": return title + " must be at most " + text(params.get("maximum")) + ".";
            case "exclusiveMinimum": return title + " must be more than " + text(params.get("exclusiveMinimum")) + ".";
            case "exclusiveMaximum": return title + " must be less than " + text(params.get("exclusiveMaximum")) + ".";
            case "multipleOf": return title + " must be a multiple of " + text(params.get("multipleOf")) + ".";
            case "minLength":
                return title + " must be at least " + text(params.get("minLength")) + " " + characters(params.get("minLength")) + " long.";
            case "maxLength":
                return title + " must be at most " + text(params.get("maxLength")) + " " + characters(params.get("maxLength")) + " long.";
            case "pattern": return title + " is not in the expected format.";
            case "format": return title + " must be " + formatName(params.get("format")) + ".";
            case "minItems":
                return title + " must have at least " + text(params.get("minItems")) + " " + items(params.get("minItems")) + ".";
            case "maxItems":
                return title + " must have at most " + text(params.get("maxItems")) + " " + items(params.get("maxItems")) + ".";
            case "uniqueItems": return title + " must not have the same item twice.";
            case "required": return title + " is required.";
            case "oneOf":
            case "refine": return title + " is not valid.";
            case "refineError": return title + " could not be checked.";
            default: return null;
        }
    }

    private static String text(Object value) {
        return formatParam(value);
    }

    /**
     * The default wording of each issue: a titled field's own, or else lint's English, which names the
     * path and what was found for whoever wrote the code.
     */
    static String defaultMessage(String code, Map<String, Object> params, Position where) {
        // A schema's own title names the whole form, not a field in it.
        Object title = params.get("title");
        if (where.mpathLength() != 0 && title instanceof String && !Reading.trim((String) title).isEmpty()) {
            String titled = titledMessage((String) title, code, params);
            if (titled != null) return titled;
        }
        List<Object> path = where.path();
        String at = subject(path);
        switch (code) {
            case "type":
                return at + " must be " + typeName(params.get("type")) + " (got " + params.get("received") + ").";
            case "const":
                return at + " must equal " + Json.stringify(params.get("const")) + ".";
            case "enum":
                return choices(params) != null ? at + " must be one of " + choices(params) + "." : at + " is not one of its choices.";
            case "minimum":
                return at + " must be at least " + text(params.get("minimum")) + " (got " + text(params.get("value")) + ").";
            case "maximum":
                return at + " must be at most " + text(params.get("maximum")) + " (got " + text(params.get("value")) + ").";
            case "exclusiveMinimum":
                return at + " must be more than " + text(params.get("exclusiveMinimum")) + " (got " + text(params.get("value")) + ").";
            case "exclusiveMaximum":
                return at + " must be less than " + text(params.get("exclusiveMaximum")) + " (got " + text(params.get("value")) + ").";
            case "multipleOf":
                return at + " must be a multiple of " + text(params.get("multipleOf")) + " (got " + text(params.get("value")) + ").";
            case "minLength":
                return at + " must be at least " + text(params.get("minLength")) + " " + characters(params.get("minLength"))
                    + " long (got " + params.get("length") + ").";
            case "maxLength":
                return at + " must be at most " + text(params.get("maxLength")) + " " + characters(params.get("maxLength"))
                    + " long (got " + params.get("length") + ").";
            case "pattern":
                return at + " does not match the expected pattern.";
            case "format":
                return at + " must be " + formatName(params.get("format")) + ".";
            case "minItems":
                return at + " must have at least " + text(params.get("minItems")) + " " + items(params.get("minItems")) + " (got " + params.get("count") + ").";
            case "maxItems":
                return at + " must have at most " + text(params.get("maxItems")) + " " + items(params.get("maxItems")) + " (got " + params.get("count") + ").";
            case "uniqueItems":
                return at + " must not repeat items (item " + params.get("index") + " repeats an earlier one).";
            case "required":
                return at + " is required.";
            case "additionalProperties":
                return at + " is not allowed.";
            case "oneOf":
                return Integer.valueOf(0).equals(params.get("matches"))
                    ? at + " does not match any of the allowed shapes."
                    : at + " must match exactly one of the allowed shapes (matched " + params.get("matches") + ").";
            case "refine":
                return at + " is not valid.";
            case "refineError":
                return at + " could not be checked.";
            case "schemaNotFound":
                return params.containsKey("field")
                    ? "Field " + Json.stringify(params.get("field")) + " was not found in schema " + Json.stringify(params.get("schema")) + "."
                    : "Schema " + Json.stringify(params.get("schema")) + " was not found.";
            default:
                return at + " is not valid.";
        }
    }

    private static final Pattern LIST_PLACEHOLDER = Pattern.compile("\\{(options|titles)\\}");

    /**
     * The message an issue carries, the first of: a check's own message, the
     * form's for the field, the schema's from the outside in, an issue entry's
     * own, the application's for the code, and the default. A message is for the
     * field it names, never for fields inside it.
     */
    static String choose(String code, Map<String, Object> params, Position lookup, Sources sources, String ownMessage) {
        if (ownMessage != null) return fillTemplate(ownMessage, params);
        // An option source's `enum` names no list, so a wording that fills one in is passed over.
        boolean listless = code.equals("enum") && !params.containsKey("options") && !params.containsKey("titles");

        Map<String, Object> formMessages = sources.form == null ? null : navigate(sources.form, lookup.mpath(), 0);
        Object form = formMessages == null ? null : formMessages.get(code);
        if ((form instanceof String || form instanceof SchemaMessage) && fits(form, listless)) {
            String said = apply(form, params, sources.info);
            if (said != null) return said;
        }

        for (Scope scope : lookup.scopes) {
            if (scope.base > lookup.mpathLength()) continue;
            Map<String, Object> scopeMessages = navigate(scope.messages, lookup.mpath(), scope.base);
            Object schemaMessage = scopeMessages == null ? null : scopeMessages.get(code);
            if (schemaMessage instanceof String && fits(schemaMessage, listless)) {
                return fillTemplate((String) schemaMessage, params);
            }
        }
        if (lookup.own != null && fits(lookup.own, listless)) return fillTemplate(lookup.own, params);

        Object app = sources.app == null ? null : sources.app.get(code);
        if (app != null && fits(app, listless)) {
            String said = apply(app, params, sources.info);
            if (said != null) return said;
        }

        return defaultMessage(code, params, lookup);
    }

    private static boolean fits(Object message, boolean listless) {
        return !listless || !(message instanceof String) || !LIST_PLACEHOLDER.matcher((String) message).find();
    }
}

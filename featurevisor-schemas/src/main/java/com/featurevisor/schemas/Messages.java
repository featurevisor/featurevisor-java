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

    private static String text(Object value) {
        return formatParam(value);
    }

    /** The default wording of each issue, in lint's English. */
    static String defaultMessage(String code, Map<String, Object> params, List<Object> path) {
        String at = subject(path);
        switch (code) {
            case "type":
                return at + " must be " + typeName(params.get("type")) + " (got " + params.get("received") + ").";
            case "const":
                return at + " must equal " + Json.stringify(params.get("const")) + ".";
            case "enum": {
                Object listed = params.containsKey("titles") ? params.get("titles") : params.get("options");
                // An option source's lookup knows no list to name.
                if (!(listed instanceof List)) return at + " is not one of its choices.";
                List<String> names = new ArrayList<>();
                for (Object option : (List<?>) listed) names.add(option instanceof String ? (String) option : Json.stringify(option));
                return at + " must be one of " + String.join(", ", names) + ".";
            }
            case "minimum":
                return at + " must be at least " + text(params.get("minimum")) + " (got " + text(params.get("value")) + ").";
            case "maximum":
                return at + " must be at most " + text(params.get("maximum")) + " (got " + text(params.get("value")) + ").";
            case "minLength":
                return at + " must be at least " + text(params.get("minLength")) + " characters long (got " + params.get("length") + ").";
            case "maxLength":
                return at + " must be at most " + text(params.get("maxLength")) + " characters long (got " + params.get("length") + ").";
            case "pattern":
                return at + " does not match the expected pattern.";
            case "format":
                return "date-time".equals(params.get("format"))
                    ? at + " must be a timestamp such as 2026-01-31T09:00:00Z."
                    : at + " must be a version such as 1.2.3.";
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
    static String choose(String code, Map<String, Object> params, List<Object> path, Lookup lookup,
            Sources sources, String ownMessage) {
        if (ownMessage != null) return fillTemplate(ownMessage, params);
        // An option source's `enum` names no list, so a wording that fills one in is passed over.
        boolean listless = code.equals("enum") && !params.containsKey("options") && !params.containsKey("titles");

        Map<String, Object> formMessages = sources.form == null ? null : navigate(sources.form, lookup.mpath, 0);
        Object form = formMessages == null ? null : formMessages.get(code);
        if ((form instanceof String || form instanceof SchemaMessage) && fits(form, listless)) {
            return apply(form, params, sources.info);
        }

        for (Scope scope : lookup.scopes) {
            if (scope.base > lookup.mpath.size()) continue;
            Map<String, Object> scopeMessages = navigate(scope.messages, lookup.mpath, scope.base);
            Object schemaMessage = scopeMessages == null ? null : scopeMessages.get(code);
            if (schemaMessage instanceof String && fits(schemaMessage, listless)) {
                return fillTemplate((String) schemaMessage, params);
            }
        }
        if (lookup.own != null && fits(lookup.own, listless)) return fillTemplate(lookup.own, params);

        Object app = sources.app == null ? null : sources.app.get(code);
        if (app != null && fits(app, listless)) return apply(app, params, sources.info);

        return defaultMessage(code, params, path);
    }

    private static boolean fits(Object message, boolean listless) {
        return !listless || !(message instanceof String) || !LIST_PLACEHOLDER.matcher((String) message).find();
    }
}

package com.featurevisor.sdk;

import com.featurevisor.sdk.Condition;
import com.featurevisor.sdk.Operator;
import java.util.EnumSet;
import java.util.Map;
import java.util.List;
import java.util.Date;
import java.util.Set;
import java.util.regex.Pattern;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;

/**
 * Conditions utility for Featurevisor SDK
 * Provides condition matching functionality
 */
public class Conditions {
    private static final Instant MIN_PORTABLE_DATE = Instant.parse("0001-01-01T00:00:00Z");
    private static final Instant MAX_PORTABLE_DATE_EXCLUSIVE = Instant.parse("+10000-01-01T00:00:00Z");

    /** JavaScript's whitespace and line terminators, for {@code \s}. */
    private static final String SPACES = "\\t\\n\\x0B\\f\\r \\x{A0}\\x{1680}\\x{2000}-\\x{200A}\\x{2028}\\x{2029}\\x{202F}\\x{205F}\\x{3000}\\x{FEFF}";
    /** Everything else, for {@code \S} inside a class. */
    private static final String NOT_SPACES = "\\x{0}-\\x{8}\\x{E}-\\x{1F}\\x{21}-\\x{9F}\\x{A1}-\\x{167F}\\x{1681}-\\x{1FFF}"
        + "\\x{200B}-\\x{2027}\\x{202A}-\\x{202E}\\x{2030}-\\x{205E}\\x{2060}-\\x{2FFF}\\x{3001}-\\x{FEFE}\\x{FF00}-\\x{10FFFF}";

    static String normalizePortableRegex(String pattern) {
        return normalizePortableRegex(pattern, "");
    }

    /**
     * A portable pattern in Java's syntax, meaning what it means in JavaScript
     * with the same flags: {@code \d} and {@code \w} are ASCII, {@code \s} is
     * JavaScript's whitespace, {@code .} refuses only JavaScript's line
     * terminators, and without {@code m} a {@code $} matches at the very end,
     * never before a final line break as Java's does.
     */
    static String normalizePortableRegex(String pattern, String flags) {
        boolean multiline = flags.indexOf('m') != -1;
        boolean dotAll = flags.indexOf('s') != -1;
        StringBuilder output = new StringBuilder();
        boolean inClass = false;
        for (int index = 0; index < pattern.length(); index++) {
            char current = pattern.charAt(index);
            if (current == '\\' && index + 1 < pattern.length()) {
                char code = pattern.charAt(++index);
                String replacement = null;
                switch (code) {
                    case 'd': replacement = inClass ? "0-9" : "[0-9]"; break;
                    case 'D': replacement = inClass ? "\\x{0}-\\x{2F}\\x{3A}-\\x{10FFFF}" : "[^0-9]"; break;
                    case 'w': replacement = inClass ? "A-Za-z0-9_" : "(?-i:[A-Za-z0-9_])"; break;
                    case 'W': replacement = inClass ? "\\x{0}-\\x{2F}\\x{3A}-\\x{40}\\x{5B}-\\x{5E}\\x{60}\\x{7B}-\\x{10FFFF}" : "(?-i:[^A-Za-z0-9_])"; break;
                    case 's': replacement = inClass ? SPACES : "[" + SPACES + "]"; break;
                    case 'S': replacement = inClass ? NOT_SPACES : "[^" + SPACES + "]"; break;
                    default: break;
                }
                if (replacement == null) output.append('\\').append(code);
                else output.append(replacement);
                continue;
            }
            if (inClass) {
                if (current == ']') inClass = false;
                output.append(current);
                continue;
            }
            if (current == '[') inClass = true;
            else if (current == '$' && !multiline) {
                output.append("\\z");
                continue;
            } else if (current == '.' && !dotAll) {
                output.append("[^\\n\\r\\x{2028}\\x{2029}]");
                continue;
            }
            output.append(current);
        }
        return output.toString();
    }
    /**
     * Functional interface for getting regex patterns.
     */
    @FunctionalInterface
    interface GetRegex {
        Pattern getRegex(String regexString, String regexFlags);
    }

    /**
     * Check if a path exists in a context object
     * @param context The context object
     * @param path The dot-separated path
     * @return True if the path exists
     */
    private static boolean pathExists(Map<String, Object> context, String path) {
        if (path.indexOf(".") == -1) {
            return context.containsKey(path);
        }

        String[] keys = path.split("\\.");
        Object current = context;

        for (String key : keys) {
            if (!(current instanceof Map)) {
                return false;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) current;
            if (!map.containsKey(key)) {
                return false;
            }
            current = map.get(key);
        }

        return true;
    }

    /**
     * Check if a condition is matched given a context
     * @param condition The condition to check
     * @param context The context to check against
     * @param getRegex Function to get regex patterns
     * @return True if the condition is matched
     */
    static boolean conditionIsMatched(
            Condition condition,
            Map<String, Object> context,
            GetRegex getRegex) {

        if (condition == null) {
            return false;
        }

        // Handle string condition (wildcard matching)
        if (condition.isStringCondition()) {
            String stringCondition = condition.getStringCondition();
            if ("*".equals(stringCondition)) {
                return true;
            }
            return false;
        }

        // Handle logical operators
        if (condition.isAndCondition()) {
            List<Condition> andConditions = condition.getAnd();
            if (andConditions == null || andConditions.isEmpty()) {
                return true;
            }
            for (Condition subCondition : andConditions) {
                if (!conditionIsMatched(subCondition, context, getRegex)) {
                    return false;
                }
            }
            return true;
        }

        if (condition.isOrCondition()) {
            List<Condition> orConditions = condition.getOr();
            if (orConditions == null || orConditions.isEmpty()) {
                return false;
            }
            for (Condition subCondition : orConditions) {
                if (conditionIsMatched(subCondition, context, getRegex)) {
                    return true;
                }
            }
            return false;
        }

        if (condition.isNotCondition()) {
            List<Condition> notConditions = condition.getNot();
            if (notConditions == null || notConditions.isEmpty()) {
                return false;
            }
            for (Condition subCondition : notConditions) {
                if (!conditionIsMatched(subCondition, context, getRegex)) {
                    return true;
                }
            }
            return false;
        }

        // Handle plain condition
        if (!condition.isPlainCondition()) {
            return false;
        }

        String attribute = condition.getAttribute();
        Operator operator = condition.getOperator();
        Object value = condition.getValue();
        String regexFlags = condition.getRegexFlags();

        if (attribute == null || operator == null) {
            return false;
        }

        // Two attributes compared. Only an attribute is read from the context alone.
        if (condition.getValueFrom() != null) {
            Object from = condition.getValueFrom().get("attribute");
            if (!(from instanceof String)) return false;
            Object left = readAttribute(context, attribute);
            Object other = left == ConditionReader.ABSENT ? left : readAttribute(context, (String) from);
            return readsAreMatched(left, other, operator);
        }

        Object contextValue = ContextUtils.getValueFromContext(context, attribute);

        return valueIsMatched(contextValue, pathExists(context, attribute), operator, value, regexFlags, getRegex);
    }

    /**
     * The value at a dotted path in the context, or {@link ConditionReader#ABSENT} when the path
     * is missing, which differs from a present null.
     */
    static Object readAttribute(Map<String, Object> context, String path) {
        if (context == null) return ConditionReader.ABSENT;
        if (path.indexOf('.') == -1) {
            Object value = context.get(path);
            return value != null || context.containsKey(path) ? value : ConditionReader.ABSENT;
        }
        Object current = context;
        for (String key : path.split("\\.")) {
            if (!(current instanceof Map)) return ConditionReader.ABSENT;
            Map<?, ?> map = (Map<?, ?>) current;
            Object next = map.get(key);
            if (next == null && !map.containsKey(key)) return ConditionReader.ABSENT;
            current = next;
        }
        return current;
    }

    /** Operators that match when only the other side of a comparison is missing. */
    private static final Set<Operator> NEGATIVES = EnumSet.of(Operator.NOT_EQUALS, Operator.NOT_IN,
        Operator.NOT_INCLUDES, Operator.NOT_INCLUDES_ANY, Operator.NOT_CONTAINS, Operator.SEMVER_NOT_EQUALS);

    /**
     * Operators that never compare with a read: patterns, which are never read from a value, and
     * those that take no value at all.
     */
    private static final Set<Operator> NEVER_READ = EnumSet.of(Operator.MATCHES, Operator.NOT_MATCHES,
        Operator.EXISTS, Operator.NOT_EXISTS, Operator.IS_NULL, Operator.NOT_NULL, Operator.EMPTY, Operator.NOT_EMPTY);

    /**
     * Compares two reads, the left side and what {@code valueFrom} reads, either of which may be
     * {@link ConditionReader#ABSENT}. A missing side follows one safe rule: no operator matches a
     * missing left side, and with only the other side missing, each negative operator matches as
     * the complement of its positive one. Patterns are never read, and operators that take no
     * value never compare with a read, so none of them match. An operator this SDK does not know,
     * null here, matches nothing either.
     */
    static boolean readsAreMatched(Object left, Object other, Operator operator) {
        if (operator == null || left == ConditionReader.ABSENT || NEVER_READ.contains(operator)) return false;
        if (other == ConditionReader.ABSENT) return NEGATIVES.contains(operator);
        // Patterns returned above, so no regular expression is ever asked for.
        return valueIsMatched(left, true, operator, other, null, (pattern, flags) -> null);
    }

    /**
     * As the comparison below, where a leaf with no {@code value} compares with nothing, as
     * JavaScript compares with undefined: {@code equals} matches only a missing read,
     * {@code notEquals} only a present one, and nothing is included in or left out of a list.
     */
    static boolean valueIsMatched(
            Object contextValue,
            boolean present,
            Operator operator,
            Object value,
            boolean hasValue,
            String regexFlags,
            GetRegex getRegex) {
        if (!hasValue) {
            switch (operator) {
                case EQUALS: return !present;
                case NOT_EQUALS: return present;
                case INCLUDES:
                case NOT_INCLUDES: return false;
                default: break;
            }
        }
        return valueIsMatched(contextValue, present, operator, value, regexFlags, getRegex);
    }

    /** Shared comparison semantics for context conditions and variable requirements. */
    static boolean valueIsMatched(
            Object contextValue,
            boolean present,
            Operator operator,
            Object value,
            String regexFlags,
            GetRegex getRegex) {
        switch (operator) {
            case IS_NULL:
                return present && contextValue == null;
            case NOT_NULL:
                return present && contextValue != null;
            case EMPTY:
                return present && empty(contextValue, true);
            case NOT_EMPTY:
                return present && empty(contextValue, false);
            case EQUALS:
                return present && equals(contextValue, value);
            case NOT_EQUALS:
                return !present || !equals(contextValue, value);
            case IN:
                return present && in(contextValue, value);
            case NOT_IN:
                // Match PHP implementation: check if value is array and context value is string/numeric/null
                if (value instanceof List &&
                    (contextValue instanceof String || contextValue instanceof Number || contextValue == null) &&
                    present) {
                    return !in(contextValue, value);
                }
                return false;
            case CONTAINS:
                return contains(contextValue, value);
            case NOT_CONTAINS:
                return contextValue instanceof String && value instanceof String && !contains(contextValue, value);
            case STARTS_WITH:
                return startsWith(contextValue, value);
            case ENDS_WITH:
                return endsWith(contextValue, value);
            case GREATER_THAN:
                return greaterThan(contextValue, value);
            case GREATER_THAN_OR_EQUALS:
                return greaterThanOrEquals(contextValue, value);
            case LESS_THAN:
                return lessThan(contextValue, value);
            case LESS_THAN_OR_EQUALS:
                return lessThanOrEquals(contextValue, value);
            case EXISTS:
                return present;
            case NOT_EXISTS:
                return !present;
            case MATCHES:
                return matches(contextValue, value, regexFlags, getRegex);
            case NOT_MATCHES:
                return contextValue instanceof String && value instanceof String && !matches(contextValue, value, regexFlags, getRegex);
            case INCLUDES:
                return includes(contextValue, value);
            case INCLUDES_ANY:
            case NOT_INCLUDES_ANY:
                if (!present || !(contextValue instanceof List) || !(value instanceof List)) return false;
                for (Object candidate : (List<?>) value) if (!isPrimitive(candidate)) return false;
                for (Object candidate : (List<?>) value) {
                    for (Object item : (List<?>) contextValue) {
                        if (equals(item, candidate)) return operator == Operator.INCLUDES_ANY;
                    }
                }
                return operator == Operator.NOT_INCLUDES_ANY;
            case NOT_INCLUDES:
                return contextValue instanceof List && isPrimitive(value) && !includes(contextValue, value);
            case SEMVER_EQUALS:
                return semverEquals(contextValue, value);
            case SEMVER_NOT_EQUALS:
                return contextValue instanceof String && value instanceof String && !semverEquals(contextValue, value);
            case SEMVER_GREATER_THAN:
                return semverGreaterThan(contextValue, value);
            case SEMVER_GREATER_THAN_OR_EQUALS:
                return semverGreaterThanOrEquals(contextValue, value);
            case SEMVER_LESS_THAN:
                return semverLessThan(contextValue, value);
            case SEMVER_LESS_THAN_OR_EQUALS:
                return semverLessThanOrEquals(contextValue, value);
            case BEFORE:
                return before(contextValue, value);
            case AFTER:
                return after(contextValue, value);
            default:
                return false;
        }
    }

    /**
     * Check if all conditions are matched given a context.
     * This mirrors the JavaScript SDK's narrow root helper without exposing the
     * instance evaluation data provider.
     */
    public static boolean allConditionsAreMatched(Object conditions, Map<String, Object> context) {
        return allConditionsAreMatched(conditions, context, null);
    }

    /**
     * Match conditions with a caller selected diagnostic level.
     */
    public static boolean allConditionsAreMatched(Object conditions, Map<String, Object> context,
            FeaturevisorLogLevel logLevel) {
        DatafileContent datafile = new DatafileContent();
        datafile.setSchemaVersion("2");
        datafile.setRevision("matcher");
        datafile.setFeatures(new java.util.HashMap<>());
        datafile.setSegments(new java.util.HashMap<>());

        return new InstanceEvaluationDataProvider(new InstanceEvaluationDataProvider.InstanceEvaluationDataProviderOptions()
            .datafile(datafile)
            .diagnostics(DiagnosticReporter.createDiagnosticReporter(
                new DiagnosticReporter.DiagnosticReporterOptions().level(logLevel))))
            .allConditionsAreMatched(conditions, context);
    }

    private static boolean equals(Object contextValue, Object conditionValue) {
        if (contextValue == null && conditionValue == null) {
            return true;
        }
        if (contextValue == null || conditionValue == null) {
            return false;
        }
        if (contextValue instanceof Number && conditionValue instanceof Number) {
            double left = ((Number) contextValue).doubleValue();
            double right = ((Number) conditionValue).doubleValue();
            return !Double.isNaN(left) && !Double.isNaN(right) && left == right;
        }
        if (contextValue instanceof String && conditionValue instanceof String) {
            return contextValue.equals(conditionValue);
        }
        if (contextValue instanceof Boolean && conditionValue instanceof Boolean) {
            return contextValue.equals(conditionValue);
        }
        return false;
    }

    private static boolean empty(Object value, boolean expectedEmpty) {
        final boolean isEmpty;
        if (value instanceof String) {
            isEmpty = ((String) value).isEmpty();
        } else if (value instanceof List) {
            isEmpty = ((List<?>) value).isEmpty();
        } else if (value instanceof Map) {
            isEmpty = ((Map<?, ?>) value).isEmpty();
        } else {
            return false;
        }
        return isEmpty == expectedEmpty;
    }

    private static boolean in(Object contextValue, Object conditionValue) {
        if (!(conditionValue instanceof List)) {
            return false;
        }

        // Handle null context value
        if (contextValue == null) {
            @SuppressWarnings("unchecked")
            List<Object> values = (List<Object>) conditionValue;
            return values.stream().anyMatch(item -> equals(item, null));
        }

        // Handle string, numeric, or null context values
        if (contextValue instanceof String || contextValue instanceof Number || contextValue == null) {
            @SuppressWarnings("unchecked")
            List<Object> values = (List<Object>) conditionValue;
            return values.stream().anyMatch(item -> equals(item, contextValue));
        }

        return false;
    }

    private static boolean contains(Object contextValue, Object conditionValue) {
        if (!(contextValue instanceof String) || !(conditionValue instanceof String)) {
            return false;
        }
        return ((String) contextValue).contains((String) conditionValue);
    }

    private static boolean startsWith(Object contextValue, Object conditionValue) {
        if (!(contextValue instanceof String) || !(conditionValue instanceof String)) {
            return false;
        }
        return ((String) contextValue).startsWith((String) conditionValue);
    }

    private static boolean endsWith(Object contextValue, Object conditionValue) {
        if (!(contextValue instanceof String) || !(conditionValue instanceof String)) {
            return false;
        }
        return ((String) contextValue).endsWith((String) conditionValue);
    }

    private static boolean greaterThan(Object contextValue, Object conditionValue) {
        if (!(contextValue instanceof Number) || !(conditionValue instanceof Number)) {
            return false;
        }
        return ((Number) contextValue).doubleValue() > ((Number) conditionValue).doubleValue();
    }

    private static boolean greaterThanOrEquals(Object contextValue, Object conditionValue) {
        if (!(contextValue instanceof Number) || !(conditionValue instanceof Number)) {
            return false;
        }
        return ((Number) contextValue).doubleValue() >= ((Number) conditionValue).doubleValue();
    }

    private static boolean lessThan(Object contextValue, Object conditionValue) {
        if (!(contextValue instanceof Number) || !(conditionValue instanceof Number)) {
            return false;
        }
        return ((Number) contextValue).doubleValue() < ((Number) conditionValue).doubleValue();
    }

    private static boolean lessThanOrEquals(Object contextValue, Object conditionValue) {
        if (!(contextValue instanceof Number) || !(conditionValue instanceof Number)) {
            return false;
        }
        return ((Number) contextValue).doubleValue() <= ((Number) conditionValue).doubleValue();
    }

    private static boolean matches(Object contextValue, Object conditionValue, String regexFlags, GetRegex getRegex) {
        if (!(contextValue instanceof String) || !(conditionValue instanceof String)) {
            return false;
        }

        Pattern regex = getRegex.getRegex((String) conditionValue, regexFlags != null ? regexFlags : "");
        if (regex == null) {
            return false;
        }

        return regex.matcher((String) contextValue).find();
    }

    private static boolean includes(Object contextValue, Object conditionValue) {
        if (!(contextValue instanceof List) || !isPrimitive(conditionValue)) {
            return false;
        }
        @SuppressWarnings("unchecked")
        List<Object> list = (List<Object>) contextValue;
        return list.stream().anyMatch(item -> equals(item, conditionValue));
    }

    private static boolean isPrimitive(Object value) {
        return value == null || value instanceof String || value instanceof Number || value instanceof Boolean;
    }

    private static boolean semverEquals(Object contextValue, Object conditionValue) {
        if (!(contextValue instanceof String) || !(conditionValue instanceof String)) {
            return false;
        }
        return CompareVersions.compareVersions((String) contextValue, (String) conditionValue) == 0;
    }

    private static boolean semverGreaterThan(Object contextValue, Object conditionValue) {
        if (!(contextValue instanceof String) || !(conditionValue instanceof String)) {
            return false;
        }
        return CompareVersions.compareVersions((String) contextValue, (String) conditionValue) == 1;
    }

    private static boolean semverGreaterThanOrEquals(Object contextValue, Object conditionValue) {
        if (!(contextValue instanceof String) || !(conditionValue instanceof String)) {
            return false;
        }
        return CompareVersions.compareVersions((String) contextValue, (String) conditionValue) >= 0;
    }

    private static boolean semverLessThan(Object contextValue, Object conditionValue) {
        if (!(contextValue instanceof String) || !(conditionValue instanceof String)) {
            return false;
        }
        return CompareVersions.compareVersions((String) contextValue, (String) conditionValue) == -1;
    }

    private static boolean semverLessThanOrEquals(Object contextValue, Object conditionValue) {
        if (!(contextValue instanceof String) || !(conditionValue instanceof String)) {
            return false;
        }
        return CompareVersions.compareVersions((String) contextValue, (String) conditionValue) <= 0;
    }

    private static boolean before(Object contextValue, Object conditionValue) {
        Instant contextDate = parseDate(contextValue);
        Instant conditionDate = parseDate(conditionValue);

        if (contextDate == null || conditionDate == null) {
            return false;
        }

        return contextDate.isBefore(conditionDate);
    }

    private static boolean after(Object contextValue, Object conditionValue) {
        Instant contextDate = parseDate(contextValue);
        Instant conditionDate = parseDate(conditionValue);

        if (contextDate == null || conditionDate == null) {
            return false;
        }

        return contextDate.isAfter(conditionDate);
    }

    /**
     * A portable timestamp, as {@code before}, {@code after} and a schema's
     * {@code format: date-time} read it, to the millisecond, or null for any other
     * value: years 0001 to 9999, offsets up to 14 hours, and fractions up to nine
     * digits.
     */
    public static Instant getPortableTimestamp(Object value) {
        return parseDate(value);
    }

    private static Instant parseDate(Object value) {
        try {
            return parsePortableDate(value);
        } catch (RuntimeException ignored) {
            // Native Date implementations can reject conversion to an instant.
            return null;
        }
    }

    private static Instant parsePortableDate(Object value) {
        Instant parsed;
        if (value instanceof Instant) {
            parsed = (Instant) value;
        } else if (value instanceof OffsetDateTime) {
            OffsetDateTime date = (OffsetDateTime) value;
            if (date.getYear() < 1 || date.getYear() > 9999) return null;
            if (Math.abs(date.getOffset().getTotalSeconds()) > 14 * 3600) return null;
            parsed = date.toInstant();
        } else if (value instanceof ZonedDateTime) {
            ZonedDateTime date = (ZonedDateTime) value;
            if (date.getYear() < 1 || date.getYear() > 9999) return null;
            if (Math.abs(date.getOffset().getTotalSeconds()) > 14 * 3600) return null;
            parsed = date.toInstant();
        } else if (value instanceof Date) {
            parsed = ((Date) value).toInstant();
        } else if (value instanceof String) {
            String text = (String) value;
            if (!text.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]{1,9})?(?:Z|[+-][0-9]{2}:[0-9]{2})")) {
                return null;
            }
            if (text.startsWith("0000-")) return null;
            if (!text.endsWith("Z")) {
                int hour = Integer.parseInt(text.substring(text.length() - 5, text.length() - 3));
                int minute = Integer.parseInt(text.substring(text.length() - 2));
                if (hour > 14 || minute > 59 || (hour == 14 && minute != 0)) return null;
            }
            OffsetDateTime date = OffsetDateTime.parse(text);
            if (Math.abs(date.getOffset().getTotalSeconds()) > 14 * 3600) return null;
            parsed = date.toInstant();
        } else {
            return null;
        }
        if (parsed.isBefore(MIN_PORTABLE_DATE) ||
            !parsed.isBefore(MAX_PORTABLE_DATE_EXCLUSIVE)) return null;
        return parsed.truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
    }
}

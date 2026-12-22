package com.featurevisor.schemas;

/**
 * The codes an issue's {@link SchemaIssue#getCode()} holds, as JavaScript's {@code IssueCode} names them, so a
 * branch on one cannot be mistyped. They are plain strings, so an application's own code, such as
 * {@code taken}, is as good as these.
 */
public final class IssueCode {
    private IssueCode() {}

    public static final String TYPE = "type";
    public static final String CONST = "const";
    public static final String ENUM = "enum";
    public static final String MINIMUM = "minimum";
    public static final String MAXIMUM = "maximum";
    public static final String EXCLUSIVE_MINIMUM = "exclusiveMinimum";
    public static final String EXCLUSIVE_MAXIMUM = "exclusiveMaximum";
    public static final String MULTIPLE_OF = "multipleOf";
    public static final String MIN_LENGTH = "minLength";
    public static final String MAX_LENGTH = "maxLength";
    public static final String PATTERN = "pattern";
    public static final String FORMAT = "format";
    public static final String MIN_ITEMS = "minItems";
    public static final String MAX_ITEMS = "maxItems";
    public static final String UNIQUE_ITEMS = "uniqueItems";
    public static final String REQUIRED = "required";
    public static final String ADDITIONAL_PROPERTIES = "additionalProperties";
    public static final String ONE_OF = "oneOf";
    public static final String REFINE = "refine";
    public static final String REFINE_ERROR = "refineError";
    public static final String SCHEMA_NOT_FOUND = "schemaNotFound";
}

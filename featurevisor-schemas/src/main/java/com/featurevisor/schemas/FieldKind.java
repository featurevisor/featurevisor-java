package com.featurevisor.schemas;

/** What a field's rules make it, for choosing an input. */
public enum FieldKind {
    TEXT("text"),
    DATE_TIME("date-time"),
    VERSION("version"),
    NUMBER("number"),
    BOOLEAN("boolean"),
    SELECT("select"),
    MULTISELECT("multiselect"),
    OBJECT("object"),
    LIST("list");

    private final String value;

    FieldKind(String value) { this.value = value; }

    /** The kind as the JavaScript package names it, such as {@code date-time}. */
    public String getValue() { return value; }

    @Override
    public String toString() { return value; }
}

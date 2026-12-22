package com.featurevisor.schemas;

/** What a field's rules say it renders as, for choosing an input. */
public enum RenderAs {
    TEXT("text"),
    DATE("date"),
    DATE_TIME("date-time"),
    VERSION("version"),
    NUMBER("number"),
    BOOLEAN("boolean"),
    SELECT("select"),
    MULTISELECT("multiselect"),
    OBJECT("object"),
    LIST("list");

    private final String value;

    RenderAs(String value) { this.value = value; }

    /** The value as the JavaScript package names it, such as {@code date-time}. */
    public String getValue() { return value; }

    @Override
    public String toString() { return value; }
}

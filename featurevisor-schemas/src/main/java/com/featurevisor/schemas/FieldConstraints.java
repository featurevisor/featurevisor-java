package com.featurevisor.schemas;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * The HTML validation attributes a field's rules imply, such as
 * {@code required} and {@code maxlength}, for a template to render on its input.
 * Each is null when the rules do not set it. Jackson writes it as JavaScript's {@code FieldConstraints},
 * {@code required}, {@code minLength}, {@code maxLength}, {@code min}, {@code max}, {@code step} and
 * {@code multiple}, leaving out what is unset.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class FieldConstraints {
    static final FieldConstraints NONE = new FieldConstraints(false, null, null, null, null, null, false, null, null);

    private final boolean required;
    private final Integer minLength;
    private final Integer maxLength;
    private final Number min;
    private final Number max;
    private final Number step;
    private final boolean multiple;
    private final Number minItems;
    private final Number maxItems;

    FieldConstraints(boolean required, Integer minLength, Integer maxLength, Number min, Number max, Number step, boolean multiple,
            Number minItems, Number maxItems) {
        this.minItems = minItems;
        this.maxItems = maxItems;
        this.required = required;
        this.minLength = minLength;
        this.maxLength = maxLength;
        this.min = min;
        this.max = max;
        this.step = step;
        this.multiple = multiple;
    }

    /** Whether an input left empty fails the rules. */
    @JsonInclude(JsonInclude.Include.NON_DEFAULT)
    public boolean isRequired() { return required; }
    /** The fewest characters of a string, or null. */
    public Integer getMinLength() { return minLength; }
    /** The most characters of a string, or null. */
    public Integer getMaxLength() { return maxLength; }
    /** The lowest number allowed, or null. */
    public Number getMin() { return min; }
    /** The highest number allowed, or null. */
    public Number getMax() { return max; }
    /** 1 for an integer. */
    public Number getStep() { return step; }
    /** The fewest items a list takes, for a counter such as "1 of 3 at least". Null when it has no minimum. */
    public Number getMinItems() { return minItems; }
    /** The most items a list takes, so an add button can stop there. Null when it has no maximum. */
    public Number getMaxItems() { return maxItems; }
    /** Whether the field is a list, as a multiple select is. */
    @JsonInclude(JsonInclude.Include.NON_DEFAULT)
    public boolean isMultiple() { return multiple; }

    /** The constraints as HTML attributes, such as {@code required} and {@code maxlength}, only those set. */
    @JsonIgnore
    public Map<String, Object> toAttributes() {
        Map<String, Object> attributes = new LinkedHashMap<>();
        if (required) attributes.put("required", true);
        if (minLength != null) attributes.put("minlength", minLength);
        if (maxLength != null) attributes.put("maxlength", maxLength);
        if (min != null) attributes.put("min", min);
        if (max != null) attributes.put("max", max);
        if (step != null) attributes.put("step", step);
        if (multiple) attributes.put("multiple", true);
        if (minItems != null) attributes.put("minitems", minItems);
        if (maxItems != null) attributes.put("maxitems", maxItems);
        return Collections.unmodifiableMap(attributes);
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof FieldConstraints)) return false;
        return toAttributes().equals(((FieldConstraints) other).toAttributes());
    }

    @Override
    public int hashCode() { return Objects.hash(toAttributes()); }

    @Override
    public String toString() { return "FieldConstraints" + toAttributes(); }
}

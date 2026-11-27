package com.featurevisor.schemas;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What a form brings to a schema's handle: its own messages by field,
 * refinements, and option sources. Build one once and reuse it, since
 * {@link Schemas#get(String, HandleOptions)} keeps a handle per options object.
 */
public final class HandleOptions {
    private final Map<String, Object> messages = new LinkedHashMap<>();
    private final List<Refinement> refinements = new ArrayList<>();
    private final List<OptionSource> optionSources = new ArrayList<>();

    /**
     * A message for an issue code at a field, such as
     * {@code message("email", "required", "Enter your email")}. An empty field is
     * the value itself, {@code items[].name} every item's name, and {@code labels.*}
     * every value of an open object.
     */
    public HandleOptions message(String field, String code, String template) {
        return put(field, code, template);
    }

    public HandleOptions message(String field, String code, SchemaMessage message) {
        return put(field, code, message);
    }

    @SuppressWarnings("unchecked")
    private HandleOptions put(String field, String code, Object message) {
        Map<String, Object> node = messages;
        for (String step : Paths.messagePath(field)) {
            Object child = node.get(step);
            if (!(child instanceof Map)) {
                child = new LinkedHashMap<String, Object>();
                node.put(step, child);
            }
            node = (Map<String, Object>) child;
        }
        node.put(code, message);
        return this;
    }

    public HandleOptions refine(Refinement... refinements) {
        Collections.addAll(this.refinements, refinements);
        return this;
    }

    public HandleOptions optionSource(OptionSource... sources) {
        Collections.addAll(this.optionSources, sources);
        return this;
    }

    Map<String, Object> getMessages() { return messages; }
    List<Refinement> getRefinements() { return refinements; }
    List<OptionSource> getOptionSources() { return optionSources; }
}

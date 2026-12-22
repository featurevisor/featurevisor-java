package com.featurevisor.schemas;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What a form brings to a schema's handle: its own messages by field,
 * refinements, and option sources. Build one once and reuse it, since
 * {@link Schemas#get(String, HandleOptions)} keeps a handle per options object,
 * compared by identity, for as long as the options object lives.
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

    /**
     * A form's messages in the shape a schema's own {@code messages} have, the same as JavaScript takes: a key
     * holding a message, text or a {@link SchemaMessage}, is an issue code, and a key holding a map is a field
     * path, read as {@link SchemaHandle#field} reads one. So {@code "address.city"} written out and
     * {@code address} holding {@code city} word the same field, and {@code items[]} or {@code []} words every item.
     */
    public HandleOptions messages(Map<String, ?> messages) {
        return nested(new ArrayList<>(), messages);
    }

    @SuppressWarnings("unchecked")
    private HandleOptions nested(List<String> at, Map<String, ?> messages) {
        for (Map.Entry<String, ?> entry : messages.entrySet()) {
            Object each = entry.getValue();
            if (each instanceof Map) {
                List<String> inside = new ArrayList<>(at);
                inside.addAll(Paths.messagePath(entry.getKey()));
                nested(inside, (Map<String, ?>) each);
            } else if (each instanceof String || each instanceof SchemaMessage) {
                put(at, entry.getKey(), each);
            } else {
                throw new IllegalArgumentException("The message for " + entry.getKey() + " is neither text, a SchemaMessage nor a map of fields");
            }
        }
        return this;
    }

    private HandleOptions put(String field, String code, Object message) {
        return put(Paths.messagePath(field), code, message);
    }

    @SuppressWarnings("unchecked")
    private HandleOptions put(List<String> steps, String code, Object message) {
        Map<String, Object> node = messages;
        for (String step : steps) {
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

    /**
     * The handles made from this object, by the instance that made them and the schema's key. The map
     * lives with this object, so options that are no longer used take their handles with them.
     */
    private final Map<SchemaHandle.Context, Map<String, SchemaHandle>> handles =
        Collections.synchronizedMap(new java.util.WeakHashMap<>());

    SchemaHandle handle(SchemaHandle.Context context, String key, boolean keep) {
        synchronized (handles) {
            Map<String, SchemaHandle> byKey = handles.get(context);
            SchemaHandle handle = byKey == null ? null : byKey.get(key);
            if (handle != null) return handle;
            handle = new SchemaHandle(context, key, this);
            if (keep) {
                if (byKey == null) handles.put(context, byKey = new java.util.HashMap<>());
                byKey.put(key, handle);
            }
            return handle;
        }
    }

    Map<String, Object> getMessages() { return messages; }
    List<Refinement> getRefinements() { return refinements; }
    List<OptionSource> getOptionSources() { return optionSources; }
}

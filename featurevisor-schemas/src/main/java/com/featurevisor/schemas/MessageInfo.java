package com.featurevisor.schemas;

import java.util.Map;
import java.util.function.Supplier;

/** What a message function and a translator get besides the issue: the context validation uses. */
public final class MessageInfo {
    private final Supplier<Map<String, Object>> context;
    private Map<String, Object> merged;

    MessageInfo(Supplier<Map<String, Object>> context) {
        this.context = context;
    }

    /** The instance's context, with any given to the validation merged over it, merged only when read. */
    public Map<String, Object> getContext() {
        if (merged == null) merged = context.get();
        return merged;
    }
}

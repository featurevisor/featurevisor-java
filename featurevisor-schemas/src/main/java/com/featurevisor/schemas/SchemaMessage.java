package com.featurevisor.schemas;

import java.util.Map;

/** A message worded in code from an issue's params, such as one that reads the context's locale. */
@FunctionalInterface
public interface SchemaMessage {
    String format(Map<String, Object> params, MessageInfo info);
}

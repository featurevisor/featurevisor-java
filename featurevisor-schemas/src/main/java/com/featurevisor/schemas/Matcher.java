package com.featurevisor.schemas;

import com.featurevisor.sdk.ConditionReader;

/** Answers a schema's conditions in its package evaluation, with {@code input} leaves reading the value at the node. */
interface Matcher {
    boolean match(Object conditions, ConditionReader input);
}

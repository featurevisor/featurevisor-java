package com.featurevisor.schemas;

/** The last step for every issue, such as translating its chosen message. Returning null keeps the message. */
@FunctionalInterface
public interface IssueTranslator {
    String translate(SchemaIssue issue, MessageInfo info);
}

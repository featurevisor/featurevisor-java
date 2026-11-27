package com.featurevisor.schemas;

import java.util.ArrayList;
import java.util.List;

/** One validation: where issues go and how they are worded. */
final class Run {
    final String schema;
    final List<SchemaIssue> issues;
    final Messages.Sources sources;
    final IssueTranslator translate;
    /** Counting {@code oneOf} branches only notes whether a branch failed, without wording anything. */
    final boolean trial;
    boolean failed;
    /** How many issues of shape were found, which hold back the {@code issues} of every object around them. */
    int shape;
    /** How many references the walk follows at this point, which only a value nested as deep can need. */
    int depth;

    Run(String schema, Messages.Sources sources, IssueTranslator translate) {
        this(schema, new ArrayList<>(), sources, translate, false);
    }

    private Run(String schema, List<SchemaIssue> issues, Messages.Sources sources, IssueTranslator translate, boolean trial) {
        this.schema = schema;
        this.issues = issues;
        this.sources = sources;
        this.translate = translate;
        this.trial = trial;
    }

    /** A run for one {@code oneOf} branch, which only notes whether it fails. */
    Run trial() {
        Run trial = new Run(schema, new ArrayList<>(), sources, translate, true);
        trial.shape = shape;
        trial.depth = depth;
        return trial;
    }

    /** The same run without the translator, for knowing which fields have issues. */
    Run untranslated() {
        return new Run(schema, new ArrayList<>(), sources, null, false);
    }
}

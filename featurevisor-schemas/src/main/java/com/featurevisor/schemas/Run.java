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
    /** The paths of the issues of shape found so far, which hold back the {@code issues} entries that read them. */
    final List<List<Object>> shapes = new ArrayList<>();
    /** How many references the walk follows at this point, which only a value nested as deep can need. */
    int depth;
    /** Answers conditions in the schema's package evaluation, with the context its modules leave. */
    final Matcher match;
    /** What the schema's rules say of it, for what is worked out once per datafile. */
    Store.Facts facts;
    /** Reads what a keyword or an entry's param names, in the same evaluation. */
    Keywords.Reader read;
    /** How the value is read, for a schema that does not read every value as given. */
    Reading reading;

    Run(String schema, Messages.Sources sources, IssueTranslator translate, Matcher match) {
        this(schema, new ArrayList<>(), sources, translate, false, match);
    }

    private Run(String schema, List<SchemaIssue> issues, Messages.Sources sources, IssueTranslator translate, boolean trial,
            Matcher match) {
        this.schema = schema;
        this.issues = issues;
        this.sources = sources;
        this.translate = translate;
        this.trial = trial;
        this.match = match;
    }

    /** A run for one {@code oneOf} branch, which only notes whether it fails. */
    Run trial() {
        Run trial = new Run(schema, new ArrayList<>(), sources, translate, true, match);
        trial.depth = depth;
        trial.read = read;
        trial.reading = reading;
        trial.facts = facts;
        return trial;
    }

    /** The same run without the translator, for knowing which fields have issues. */
    Run untranslated() {
        Run copy = new Run(schema, new ArrayList<>(), sources, null, false, match);
        copy.read = read;
        copy.reading = reading;
        copy.facts = facts;
        return copy;
    }
}

package com.featurevisor.schemas;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** One validation: where issues go and how they are worded. */
final class Run {
    final String schema;
    final List<SchemaIssue> issues;
    private final Map<String, Object> form;
    private final Map<String, Object> app;
    private final Store.Scope scope;
    private Messages.Sources sources;
    final IssueTranslator translate;
    /** Counting {@code oneOf} branches only notes whether a branch failed, without wording anything. */
    final boolean trial;
    boolean failed;
    /** The paths of the issues of shape found so far, which hold back the {@code issues} entries that read them. */
    List<List<Object>> shapes = NO_SHAPES;
    private static final List<List<Object>> NO_SHAPES = List.of();
    /** How many references the walk follows at this point, which only a value nested as deep can need. */
    int depth;
    /** The references being followed, each key beside how deep in the value it was followed. */
    List<Object> following;
    /** Answers conditions in the schema's package evaluation, with the context its modules leave. */
    final Matcher match;
    /** The object the field being validated sits in, whose fields a lookup's key can read. */
    Object around;
    /** How the value is read, for a schema that does not read every value as given. */
    Reading reading;

    Run(String schema, Map<String, Object> form, Map<String, Object> app, Store.Scope scope, IssueTranslator translate) {
        this(schema, new ArrayList<>(), form, app, scope, null, translate, false);
    }

    private Run(String schema, List<SchemaIssue> issues, Map<String, Object> form, Map<String, Object> app, Store.Scope scope,
            Messages.Sources sources, IssueTranslator translate, boolean trial) {
        this.schema = schema;
        this.issues = issues;
        this.form = form;
        this.app = app;
        this.scope = scope;
        this.sources = sources;
        this.translate = translate;
        this.trial = trial;
        this.match = scope;
    }

    /** What wording the form and the instance bring, made when an issue first needs it. */
    Messages.Sources sources() {
        Messages.Sources found = sources;
        if (found == null) sources = found = new Messages.Sources(form, app, new MessageInfo(scope::context));
        return found;
    }

    /** Notes the path of an issue of shape, which holds back the {@code issues} entries that read it. */
    void shape(List<Object> path) {
        if (shapes == NO_SHAPES) shapes = new ArrayList<>();
        shapes.add(path);
    }

    /** Whether a branch of a {@code oneOf} took a value, and where it was asked. */
    static final class Trial {
        final Object around;
        final int level;
        final int depth;
        final String followed;
        final boolean failed;
        /** The value as the branch read it. */
        final Object read;

        Trial(Object around, int level, int depth, String followed, boolean failed, Object read) {
            this.around = around;
            this.level = level;
            this.depth = depth;
            this.followed = followed;
            this.failed = failed;
            this.read = read;
        }
    }

    /** The run of the validation a branch is tried in, or this one. */
    private Run whole = this;
    /** What each branch tried said of a value, by the branch and the value, kept by the validation's own run. */
    private Map<Object, Map<Object, List<Trial>>> trials;

    List<Trial> trialsOf(Object branch, Object value) {
        if (whole.trials == null) whole.trials = new IdentityHashMap<>();
        return whole.trials.computeIfAbsent(branch, key -> new IdentityHashMap<>()).computeIfAbsent(value, key -> new ArrayList<>(1));
    }

    /** A run for one {@code oneOf} branch, which only notes whether it fails. */
    Run trial() {
        Run trial = new Run(schema, new ArrayList<>(), form, app, scope, sources, translate, true);
        trial.depth = depth;
        trial.following = following;
        trial.reading = reading;
        trial.around = around;
        trial.whole = whole;
        return trial;
    }

    /** The same run without the translator, for knowing which fields have issues. */
    Run untranslated() {
        Run copy = new Run(schema, new ArrayList<>(), form, app, scope, sources, null, false);
        copy.reading = reading;
        copy.around = around;
        return copy;
    }

    /**
     * Reports only the issue entries of the objects above this depth, for a field of a view, which judges the
     * entries around it on the whole input and its own below it. Negative for a run that reports them all.
     */
    int entriesAbove = -1;

    /** With it, a validation only notes where an issue entry reports, without wording anything. */
    Paths.PathTree entries;

    /** The same run for the entries around a field, with issues of its own. */
    Run forEntries(int above) {
        Run copy = new Run(schema, new ArrayList<>(), form, app, scope, sources, null, false);
        copy.reading = reading;
        copy.around = around;
        copy.entriesAbove = above;
        return copy;
    }

    /** Reads what a keyword or an entry's param names, in the same evaluation, or null where none began. */
    Keywords.Reader read() {
        return match instanceof Store.Scope ? ((Store.Scope) match).reader() : null;
    }
}

package com.featurevisor.schemas;

import com.fasterxml.jackson.core.type.TypeReference;
import com.featurevisor.sdk.ConditionReader;
import com.featurevisor.sdk.Evaluation;
import com.featurevisor.sdk.FeaturevisorUnsubscribe;
import com.featurevisor.sdk.PackageAnswer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A schema's handle, or a field's. Everything it does reads the current
 * datafile when it is used, so one handle stays right for the life of an
 * application, and handles are safe to share between threads.
 *
 * <pre>{@code
 * SchemaHandle signUp = schemas.get("signUp");
 * SchemaResult result = signUp.validate(request);
 * FieldConstraints email = signUp.field("email").getConstraints();
 * }</pre>
 */
public final class SchemaHandle {
    private enum CheckKind { REFINE, LOOKUP }

    /** How many field handles a handle keeps for the paths asked of it. */
    private static final int MAX_FIELD_HANDLES = 4096;

    /** How often defaults are read again under what they gave. Two that depend on each other never settle. */
    private static final int MAX_STARTING_ROUNDS = 10;

    /** For an SDK whose evaluations read nothing for a package, so a form is described without what it would read. */
    private static final Keywords.Reader NOTHING_READ = source -> ConditionReader.ABSENT;

    /** A check in code, with its path read once, relative to the handle that runs it. */
    private static final class Check {
        final Object owner;
        final CheckKind kind;
        final List<Paths.Step> steps;
        final List<List<Paths.Step>> reads;

        Check(Object owner, CheckKind kind, List<Paths.Step> steps, List<List<Paths.Step>> reads) {
            this.owner = owner;
            this.kind = kind;
            this.steps = steps;
            this.reads = reads;
        }
    }

    /** A check's path and what it says it reads, as steps. */
    private static final class CheckPaths {
        final List<Paths.Step> steps;
        final List<List<Paths.Step>> reads;
        /** The path as steps are written. */
        final String target;

        CheckPaths(String path, List<String> reads) {
            this.steps = Paths.parse(path);
            this.reads = parseReads(reads);
            this.target = Paths.formatSteps(steps);
        }
    }

    /** What every handle of a view shares, until the datafile or the context changes. */
    private static final class ViewShared {
        final Object entry;
        final long context;
        /** How many datafiles the instance had accepted, which moves on every one, whatever its revision says. */
        final int generation;
        final Views.Adjusted adjusted = new Views.Adjusted();
        /** The values as the rules read them, once a handle has asked. */
        volatile Object[] read;
        volatile Judged judged;

        ViewShared(Object entry, long context, int generation) {
            this.entry = entry;
            this.context = context;
            this.generation = generation;
        }
    }

    /**
     * What validating the fields of a view needs of its own values, worked out once while each field is
     * validated with the value the view holds for it, as a form's are, and kept for the context the rules
     * were answered with.
     */
    private static final class Judged {
        /** A copy, since a module can change what it gave. */
        final Object context;
        /** The values as validating reads them. */
        final Object values;
        /** Where the issue entries report in them, once a field has asked. */
        volatile Paths.PathTree entries;

        Judged(Object context, Object values) {
            this.context = context;
            this.values = values;
        }
    }

    /** A view's input and context, and the depth of the handle {@code withInput} was called on, where the input sits. */
    private static final class View {
        final Object values;
        final Map<String, Object> context;
        final int from;
        volatile ViewShared shared;

        View(Object values, Map<String, Object> context, int from) {
            this.values = values;
            this.context = context;
            this.from = from;
        }
    }

    /** What a handle needs from the instance that made it. */
    static final class Context {
        final Store store;
        final SchemasOptions options;
        final Schemas schemas;

        Context(Store store, SchemasOptions options, Schemas schemas) {
            this.store = store;
            this.options = options;
            this.schemas = schemas;
        }
    }

    /** Where a field sits, and how its value is read there. */
    private static final class Located {
        final Validator validate;
        final Store.Location field;
        /** The value as the rules read it, or {@link ConditionReader#ABSENT}. */
        final Object value;
        /** The whole input as the rules read it, in a view from the schema's root, or the value. */
        final Object input;
        /** For a list's item without a title of its own, the list's. */
        final String listTitle;
        /** Whether the field, validated alone without a value, is one that is missing. */
        boolean required;
        /** For a field of a view, the view's whole input, whose objects' entries about the field it runs. */
        Whole whole;

        Located(Validator validate, Store.Location field, Object value, Object input, String listTitle) {
            this.listTitle = listTitle;
            this.validate = validate;
            this.field = field;
            this.required = field.required;
            this.value = value;
            this.input = input;
        }
    }

    /** A view's whole input, with a field's value in its place, and where the field sits in it. */
    private static final class Whole {
        final Validator validate;
        final Object value;
        final Position at;
        /** The field's path from the view's root. */
        final List<Object> inside;
        /** What is kept of the input, where the field's value is the one the view holds, or null. */
        final Judged judged;

        Whole(Validator validate, Object value, Position at, List<Object> inside, Judged judged) {
            this.judged = judged;
            this.validate = validate;
            this.value = value;
            this.at = at;
            this.inside = inside;
        }
    }

    /** What a handle describes: its node, in a view resolved, and where its field stands. */
    private static final class Described {
        final Object node;
        final boolean required;
        final boolean excluded;
        /** Whether an object it sits in is read only. */
        boolean readOnly;
        /** The field's value in a view, as the rules read it. */
        final Object value;

        Described(Object node, boolean required, boolean excluded, Object value) {
            this.node = node;
            this.required = required;
            this.excluded = excluded;
            this.value = value;
        }
    }

    /** The node, in a view resolved, and what members derived from it, until any schema changes. */
    private static final class Memo {
        final Object entry;
        final int generation;
        /** How many times the context or sticky values had changed, for a view or a schema whose keywords read them. */
        final Long contextVersion;
        /** What the handle describes, worked out when a member first needs it. */
        volatile Object[] described;
        final Map<String, Object> made = new ConcurrentHashMap<>();

        Memo(Object entry, int generation, Long contextVersion) {
            this.entry = entry;
            this.generation = generation;
            this.contextVersion = contextVersion;
        }
    }

    /** What the datafile's rules say of the schema, kept with the entry and revision it was worked out for. */
    private static final class Remembered {
        final Object entry;
        final int generation;
        final Store.Facts facts;
        /** The entry and its validator, made the first time a validation needs them. */
        volatile Resolver.Resolved resolved;

        Remembered(Object entry, int generation, Store.Facts facts) {
            this.entry = entry;
            this.generation = generation;
            this.facts = facts;
        }
    }

    private final Context context;
    private final String key;
    private final List<Paths.Step> steps;
    /** The path as text, made when first read. */
    private volatile String path;
    private final HandleOptions.Form options;
    private final View view;
    /** The handle a field was asked from, the schema's or a view's, or null for that handle itself. */
    private final SchemaHandle base;
    private volatile Map<String, SchemaHandle> handles;
    private volatile Memo memo;
    private volatile Remembered remembered;
    private volatile List<CheckPaths> checkPaths;

    SchemaHandle(Context context, String key, HandleOptions.Form options) {
        this(context, key, options, List.of(), null);
    }

    private SchemaHandle(Context context, String key, HandleOptions.Form options, List<Paths.Step> steps, View view) {
        this(context, key, options, steps, view, null);
    }

    private SchemaHandle(Context context, String key, HandleOptions.Form options, List<Paths.Step> steps, View view,
            SchemaHandle base) {
        this.base = base;
        this.context = context;
        this.key = key;
        this.options = options;
        this.steps = steps;
        this.view = view;
    }

    /**
     * No value, for a field's handle to validate: a form library with nothing in a field has none, which is
     * not {@code null}, a value. It fails only if the field is required, as a key that is missing does.
     */
    public static final Object ABSENT = ConditionReader.ABSENT;

    /** The schema's key, such as {@code signUp}. */
    public String getKey() { return key; }

    /** The field's path in its schema, such as {@code address.city} or {@code items[].name}, or empty for the schema. */
    public String getPath() {
        String text = path;
        if (text == null) path = text = Paths.formatSteps(steps);
        return text;
    }

    /** Its own key in the object it sits in, such as {@code city}, or empty for the schema itself. */
    public String getName() {
        if (steps.isEmpty()) return "";
        return String.valueOf(steps.get(steps.size() - 1).part());
    }

    // Validation

    /** Validates a value: maps, lists and primitives, a Jackson {@code JsonNode}, or an object Jackson can convert. */
    public SchemaResult validate(Object value) {
        return validate(value, null);
    }

    /**
     * Validates a value with a context merged over the instance's. Checks in code
     * that answer later are waited for, so prefer {@link #validateAsync} for those
     * where blocking a thread matters.
     */
    public SchemaResult validate(Object value, Map<String, Object> context) {
        Object input;
        try {
            input = Json.plain(value);
        } catch (IllegalArgumentException unreadable) {
            return unreadable(value);
        }
        Answered answered = answered(context, input);
        Located located = answered.located;
        List<Check> checks = located == null ? List.of() : checks();
        // Rules that answer at once make no future.
        if (checks.isEmpty()) return result(value, input, answered.read, answered.run.issues);
        CompletableFuture<SchemaResult> result = runChecks(value, input, answered.read, context, answered.run, located, checks);
        try {
            return result.get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            result.cancel(true);
            throw new CompletionException(interrupted);
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof RuntimeException) throw (RuntimeException) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw new CompletionException(cause);
        }
    }

    /** As {@link #validate(Object)}, without waiting for checks. */
    public CompletableFuture<SchemaResult> validateAsync(Object value) {
        return validateAsync(value, null);
    }

    /**
     * Validates a value, completing when every check in code has answered. The
     * rules and checks that answer at once run on the calling thread. Cancelling the
     * future stops waiting for the checks, and does not reach the application's own work.
     */
    public CompletableFuture<SchemaResult> validateAsync(Object value, Map<String, Object> context) {
        Object input;
        try {
            input = Json.plain(value);
        } catch (IllegalArgumentException unreadable) {
            return CompletableFuture.completedFuture(unreadable(value));
        }
        // The rules answer in the schema's evaluation, and checks in code run after it. What goes wrong before
        // a check runs, such as a translator that throws, fails the future, as a check's own failure does.
        try {
            Answered answered = answered(context, input);
            Run run = answered.run;
            Located located = answered.located;
            List<Check> checks = located == null ? List.of() : checks();
            if (checks.isEmpty()) return CompletableFuture.completedFuture(result(value, input, answered.read, run.issues));
            return runChecks(value, input, answered.read, context, run, located, checks);
        } catch (RuntimeException | Error failed) {
            return CompletableFuture.failedFuture(failed);
        }
    }

    /** A value too deep to read, or with two keys that read alike, is no value a rule can judge, so it fails closed. */
    private SchemaResult unreadable(Object value) {
        Position root = new Position(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), null);
        String message = Messages.defaultMessage("refineError", new LinkedHashMap<>(), root);
        return new SchemaResult(value,
            List.of(new SchemaIssue(message, new ArrayList<>(), "refineError", new LinkedHashMap<>(), key, null)));
    }

    /**
     * A validation's result: the value as the rules read it when it passes, which is the value given where
     * they read all of it as it is, a request object included, and the value given otherwise.
     */
    private static SchemaResult result(Object value, Object input, Object read, List<SchemaIssue> issues) {
        if (!issues.isEmpty()) return new SchemaResult(value, issues);
        boolean same = read == input || (read instanceof String && read.equals(input));
        return new SchemaResult(same ? value : read, issues);
    }

    /** Whether a value passes. */
    public boolean isValid(Object value) {
        return validate(value).isValid();
    }

    /** Whether a value passes, with a context. */
    public boolean isValid(Object value, Map<String, Object> context) {
        return validate(value, context).isValid();
    }

    /**
     * The value as the rules read it, converted to a type with Jackson, so a handler gets its own class, whether
     * the rules changed the value or not. A {@link SchemaException} with the issues found when it
     * does not pass, and an {@link IllegalArgumentException} when the value cannot become the type.
     */
    public <T> T parse(Object value, Class<T> type) {
        return parse(value, (Map<String, Object>) null, type);
    }

    /** What was checked, converted to a class, with a context. */
    public <T> T parse(Object value, Map<String, Object> context, Class<T> type) {
        return Json.convert(parse(value, context), type);
    }

    /** What was checked, converted to a generic type. */
    public <T> T parse(Object value, TypeReference<T> type) {
        return parse(value, (Map<String, Object>) null, type);
    }

    /** What was checked, converted to a generic type, with a context. */
    public <T> T parse(Object value, Map<String, Object> context, TypeReference<T> type) {
        return Json.convert(parse(value, context), type);
    }

    /** The value as the rules read it, or a {@link SchemaException} with the issues found. */
    public Object parse(Object value) {
        return parse(value, (Map<String, Object>) null);
    }

    /** Whether the value passes, completing when every check in code has answered, as {@link #validateAsync} does. */
    public CompletableFuture<Boolean> isValidAsync(Object value) {
        return isValidAsync(value, (Map<String, Object>) null);
    }

    /** Whether a value passes, with a context, without waiting for checks. */
    public CompletableFuture<Boolean> isValidAsync(Object value, Map<String, Object> context) {
        return validateAsync(value, context).thenApply(SchemaResult::isValid);
    }

    /** The value as the rules read it, or a future that fails with a {@link SchemaException}. */
    public CompletableFuture<Object> parseAsync(Object value) {
        return parseAsync(value, (Map<String, Object>) null);
    }

    /** What was checked, later, with a context. */
    public CompletableFuture<Object> parseAsync(Object value, Map<String, Object> context) {
        return validateAsync(value, context).thenApply(result -> {
            if (!result.isValid()) throw new SchemaException(key, result.getIssues());
            return result.getValue();
        });
    }

    /** What was checked, later, converted to a class. */
    public <T> CompletableFuture<T> parseAsync(Object value, Class<T> type) {
        return parseAsync(value).thenApply(read -> Json.convert(read, type));
    }

    /** What was checked, later, converted to a class, with a context. */
    public <T> CompletableFuture<T> parseAsync(Object value, Map<String, Object> context, Class<T> type) {
        return parseAsync(value, context).thenApply(read -> Json.convert(read, type));
    }

    /** The value that was checked, or a {@link SchemaException}, with a context. */
    public Object parse(Object value, Map<String, Object> context) {
        SchemaResult result = validate(value, context);
        if (!result.isValid()) throw new SchemaException(key, result.getIssues());
        return result.getValue();
    }

    /**
     * Runs the body with a run in a read of the schema, so modules see it and its
     * conditions read the context they leave, for what answers nothing on its own.
     */
    private <T> T evaluated(Map<String, Object> given, Function<Run, T> body) {
        Object entry = context.store.entry(key);
        return context.store.read(key, contextFor(given), scope -> body.apply(run(scope, entry)));
    }

    /** The context a call evaluates with: a view's, with one given to the call merged over it. */
    private Map<String, Object> contextFor(Map<String, Object> given) {
        if (view == null || view.context == null) return given;
        Map<String, Object> merged = new LinkedHashMap<>(view.context);
        if (given != null) merged.putAll(given);
        return merged;
    }

    /** The facts of the schema's entry, kept with this handle so a validation does not look them up. */
    private Store.Facts factsOf(Object entry) {
        return rememberedFor(entry).facts;
    }

    private Remembered rememberedFor(Object entry) {
        Remembered current = remembered;
        int generation = context.store.edition();
        if (current != null && current.entry == entry && current.generation == generation) return current;
        current = new Remembered(entry, generation, context.store.facts(key));
        remembered = current;
        return current;
    }

    /** The schema's entry and its validator, kept with this handle until any schema changes. */
    @SuppressWarnings("unchecked")
    private Resolver.Resolved resolved() {
        Store store = context.store;
        Map<String, Object> entry = store.entry(key);
        if (entry == null) return null;
        Remembered current = rememberedFor(entry);
        Resolver.Resolved found = current.resolved;
        if (found == null) current.resolved = found = new Resolver.Resolved(entry, store.compile(entry));
        return found;
    }

    private Run run(Store.Scope scope, Object entry) {
        Store store = context.store;
        Run run = new Run(key, options == null ? null : options.getMessages(), context.options.getMessages(), scope,
            context.options.getTranslator());
        if (factsOf(entry).readsInput()) run.reading = new Reading(Views.adjuster(store, scope, true), store);
        return run;
    }

    /**
     * Validates a value against the schema's rules in the schema's evaluation, and leaves the run
     * with its issues, where the field sits and what the rules read.
     */
    private final class Answered implements Function<Store.Scope, PackageAnswer> {
        private final Object value;
        Run run;
        Located located;
        Object read;

        Answered(Object value) {
            this.value = value;
            this.read = value;
        }

        @Override
        public PackageAnswer apply(Store.Scope scope) {
            Resolver.Resolved root = resolved();
            run = run(scope, root == null ? null : root.node);
            located = applyRules(value, run, root);
            if (located != null && run.reading != null) read = run.reading.settled(located.field.node, located.value);
            return answerOf(run, root);
        }
    }

    /** The answer of a valid validation of the schema's entry, made once per entry. */
    private static final class ValidAnswer {
        final Object node;
        final PackageAnswer answer;

        ValidAnswer(Object node, PackageAnswer answer) {
            this.node = node;
            this.answer = answer;
        }
    }

    private volatile ValidAnswer valid;

    /** Shared by every valid answer, which has no issues to list. */
    private static final List<Object> NO_ISSUES = List.of();

    /**
     * Validates a value against the schema's rules in the schema's evaluation as an answer, so
     * modules see the validation through every phase and observers count it, and answers from
     * what comes back: {@code valid} drops the rules' issues, and an evaluation that failed, or
     * {@code invalid} with no issue to show, fails the value closed, since no value can be shown
     * to meet rules that could not be read. The schema is resolved once.
     */
    private Answered answered(Map<String, Object> given, Object value) {
        Map<String, Object> merged = contextFor(given);
        Answered answered = new Answered(value);
        Evaluation evaluation = context.store.evaluate(key, merged, answered);
        // A module that failed before the callback leaves no run.
        if (answered.run == null) answered.run = run(new Store.Scope(merged != null ? merged : Map.of(), null), context.store.entry(key));
        Run run = answered.run;
        if ("valid".equals(evaluation.getReason())) {
            if (!run.issues.isEmpty()) run.issues.clear();
        } else if (Evaluation.REASON_ERROR.equals(evaluation.getReason()) || run.issues.isEmpty()) {
            run.issues.clear();
            answered.located = null;
            Engine.report(run, new Position(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), null), "refineError",
                new LinkedHashMap<>());
            Engine.translate(run, 0);
        }
        return answered;
    }

    /**
     * What a validation of the schema's rules answers for modules: its reason, and each issue by
     * its path, its code, the key of the {@code issues} entry that reported it and the mutation that
     * set its rule, never a value or a message, since either can carry what people typed. A missing
     * schema has no hash. Every valid validation of an entry shares one answer.
     */
    private PackageAnswer answerOf(Run run, Resolver.Resolved root) {
        if (!run.failed && root != null) {
            ValidAnswer cached = valid;
            if (cached != null && cached.node == root.node) return cached.answer;
            PackageAnswer answer = new PackageAnswer("valid", details(true, root.node.get("hash"), NO_ISSUES));
            valid = new ValidAnswer(root.node, answer);
            return answer;
        }
        Object hash = root == null ? null : root.node.get("hash");
        if (!run.failed) return new PackageAnswer("schema_not_found", details(true, null, NO_ISSUES));
        List<Object> issues = new ArrayList<>(run.issues.size());
        for (SchemaIssue issue : run.issues) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("path", issue.getPath());
            item.put("code", issue.getCode());
            // An entry's key tells apart entries that report at one path. It is authored text, never a value.
            if (issue.getCode().equals("refine") && issue.getParams().get("refine") instanceof String) {
                item.put("refine", issue.getParams().get("refine"));
            }
            if (issue.getMutation() != null) item.put("mutation", issue.getMutation());
            issues.add(Collections.unmodifiableMap(item));
        }
        return new PackageAnswer(root != null ? "invalid" : "schema_not_found",
            details(false, hash, Collections.unmodifiableList(issues)));
    }

    private static Map<String, Object> details(boolean valid, Object hash, List<Object> issues) {
        return hash == null ? Map.of("valid", valid, "issues", issues) : Map.of("valid", valid, "hash", hash, "issues", issues);
    }

    /** A value read outside a view: as a field, which can be absent, or as a schema's own value or a list's item. */
    private Object readAlone(Object node, Object value, Reading reading) {
        Paths.Step last = steps.isEmpty() ? null : steps.get(steps.size() - 1);
        if (last == null || last.kind == Paths.Kind.INDEX || last.kind == Paths.Kind.ITEMS) return reading.read(node, value);
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("field", node);
        Map<String, Object> holder = new LinkedHashMap<>();
        holder.put("properties", properties);
        Map<String, Object> given = new LinkedHashMap<>();
        given.put("field", value);
        return Store.childValue(reading.read(holder, given), "field");
    }

    /** What a view keeps of its own values for validating, made again when a module gives another context. */
    private Judged judgedOf(View view, Run run, Object root, Reading reading) {
        ViewShared shared = sharedOf(view, root);
        Judged judged = shared.judged;
        Object context = run.sources().info.getContext();
        if (judged == null || !java.util.Objects.equals(judged.context, context)) {
            judged = new Judged(copied(context), readView(root, view.values, reading, view.from));
            shared.judged = judged;
        }
        return judged;
    }

    /** A view's values as the rules read them, from the handle {@code withInput} was called on. */
    private Object readView(Object root, Object values, Reading reading, int from) {
        if (reading == null) return values;
        Object start = root;
        if (from != 0) {
            Store.Location found = Store.locate(context.store, root, steps.subList(0, from), List.of(), List.of(), null);
            if (found == null) return values;
            start = found.node;
        }
        return reading.read(start, values);
    }

    /** How a handle outside a view walks: with the mutations that always apply, for a schema that has any. */
    private Store.Walk plainWalk(Store.Facts facts, Matcher match) {
        Store store = context.store;
        // The mutations whose conditions read no input, answered by the schema's evaluation, or those that always apply.
        if (match != null && facts.contextMutates()) {
            return new Store.Walk(ConditionReader.ABSENT, 0, Views.adjuster(store, Views.contextOnly(match), true), true);
        }
        return facts.alwaysChanges() ? new Store.Walk(ConditionReader.ABSENT, 0, Views.always(store), true) : null;
    }

    /** The title an item without one of its own takes: its list's, or the nearest list's with one where lists nest. */
    private String listTitleOf(Object node, List<Paths.Step> path, Store.Walk walk) {
        // Looking through every list costs the square of a path's length, so a path no form holds is not.
        if (path.size() > Paths.MAX_PATH_STEPS) return null;
        for (int end = path.size() - 1; end >= 0; end--) {
            Paths.Kind kind = path.get(end).kind;
            if (kind != Paths.Kind.INDEX && kind != Paths.Kind.ITEMS) return null;
            Store.Location list = Store.locate(context.store, node, path.subList(0, end), List.of(), List.of(), walk);
            String title = list == null ? null : Engine.titleOf(list.node, context.store);
            if (title != null) return title;
        }
        return null;
    }

    /** The key of the open object's value that steps lead to, which its issues carry, and null elsewhere. */
    private static String openKeyOf(List<Paths.Step> path, List<String> mpath) {
        if (path.isEmpty() || mpath.isEmpty() || !"*".equals(mpath.get(mpath.size() - 1))) return null;
        Paths.Step last = path.get(path.size() - 1);
        return last.kind == Paths.Kind.KEY ? last.key : null;
    }

    /**
     * Where this handle's field sits in its schema, or null when the datafile lacks it. In a view, the
     * fields around it read the view's values, with the value being validated in the field's place.
     */
    private Located locateField(Object value, Run run, Resolver.Resolved root) {
        Store store = context.store;
        if (root == null) return null;
        Reading reading = run.reading;
        List<Paths.Step> inside = view == null ? List.of() : steps.subList(view.from, steps.size());
        // A row far past the end of its list is not made, so a field path from a request costs what it names, and its value is read alone.
        boolean placeable = view == null || Views.canPlace(view.values, inside);
        Object given = view == null ? null : placeable ? Views.place(view.values, inside, value) : view.values;
        boolean holdsEntries = view != null && placeable && factsOf(root.node).holdsEntries();
        // Reading the input and judging its entries cost as much as the whole form, so the fields that hold the
        // view's values share them. A field's own object is handed on to the caller, which can change it, so it
        // is read for itself.
        Judged judged = view != null && (reading != null || holdsEntries) && given == view.values
                && !(value instanceof Map || value instanceof List)
            ? judgedOf(view, run, root.node, reading) : null;
        Object values = view == null ? null : judged != null ? judged.values : readView(root.node, given, reading, view.from);
        Store.Walk walk = view == null ? plainWalk(factsOf(root.node), run.match)
            : new Store.Walk(values, view.from, Views.adjuster(store, run.match, true));
        Store.Location field = Store.locate(store, root.node, steps, List.of(), List.of(), walk);
        if (field == null) return null;
        // A path that names one place in a view has been read there. Any other is read alone.
        boolean placed = view != null && placeable;
        for (Paths.Step step : inside) placed = placed && (step.kind == Paths.Kind.KEY || step.kind == Paths.Kind.INDEX);
        Object read = reading == null ? value : placed ? field.value : readAlone(field.node, value, reading);
        Located found = new Located(store.compile(field.node), field, read, inRootView() ? values : read,
            listTitleOf(root.node, steps, walk));
        // An optional object the input does not hold, or that holds no values once read, asks for none of
        // its fields, as validating the whole input does not.
        if (placed && inside.size() > 1 && field.around == ConditionReader.ABSENT) found.required = false;
        // The entries of the objects around a field judge the view's whole input, as validating it would.
        if (holdsEntries && placed && !inside.isEmpty()) {
            Store.Location start = view.from == 0 ? new Store.Location(root.node, List.of(), List.of(), null, false, null, null, false, true)
                : Store.locate(store, root.node, steps.subList(0, view.from), List.of(), List.of(), null);
            if (start != null) {
                List<Object> path = new ArrayList<>();
                for (Paths.Step step : inside) path.add(step.kind == Paths.Kind.INDEX ? (Object) step.index : step.key);
                found.whole = new Whole(store.compile(start.node), values, new Position(List.of(), start.mpath, start.scopes, null), path,
                    judged);
            }
        }
        return found;
    }

    /** The node as the datafile holds it, whose every mutation and issue says what its rules read. */
    private Object written() {
        Store store = context.store;
        Resolver.Resolved root = store.resolve(key);
        Store.Location field = root == null ? null : Store.locate(store, root.node, steps, List.of(), List.of(), null);
        return field == null ? null : field.node;
    }

    /**
     * The issues a field's own node cannot report: those the entries of the objects around it report about the
     * field, or a field inside it, judged on the view's whole input. Their paths start at the field, as its own do.
     */
    private static void entriesAround(Whole whole, Run run) {
        // Every field of a form asks for the same input, so where its entries report is found once,
        // and only the fields they report about word them.
        Judged judged = whole.judged;
        if (judged != null) {
            Paths.PathTree entries = judged.entries;
            if (entries == null) {
                Run collect = run.forEntries(-1);
                collect.entries = entries = new Paths.PathTree();
                collect.around = null;
                whole.validate.validate(whole.value, collect, whole.at);
                judged.entries = entries;
            }
            if (!entries.reaches(whole.inside)) return;
        }
        Run around = run.forEntries(whole.inside.size());
        whole.validate.validate(whole.value, around, whole.at);
        for (SchemaIssue issue : around.issues) {
            if (!issue.getCode().equals("refine") || !Paths.isAtOrInside(issue.getPath(), whole.inside)) continue;
            run.issues.add(new SchemaIssue(issue.getMessage(), new ArrayList<>(issue.getPath().subList(whole.inside.size(), issue.getPath().size())),
                issue.getCode(), issue.getParams(), issue.getSchema(), issue.getMutation()));
            run.failed = true;
        }
    }

    private Located applyRules(Object value, Run run, Resolver.Resolved root) {
        Located located = locateField(value, run, root);
        if (located == null) {
            // A field the schema lacks is not a schema the datafile lacks.
            if (context.store.entry(key) == null) context.store.reportMissing(key);
            Position position = new Position(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), null);
            Engine.report(run, position, "schemaNotFound",
                steps.isEmpty() ? Engine.params("schema", key) : Engine.params("schema", key, "field", getPath()));
        } else if (located.field.excluded) {
            // Whatever it holds, what does not apply is not judged.
        } else if (located.value == ConditionReader.ABSENT && !steps.isEmpty()) {
            // A field validated alone, as form libraries' field validators do, is absent, and fails only if required.
            if (located.required) {
                // A key an open object requires is worded by its own key, as validating the whole value words it,
                // while its value's rules are worded by "*".
                List<String> mpath = located.field.mpath;
                String openKey = openKeyOf(steps, mpath);
                Position missing;
                if (openKey != null) {
                    List<String> own = new ArrayList<>(mpath.subList(0, mpath.size() - 1));
                    own.add(openKey);
                    missing = Engine.missingField(new ArrayList<>(), own, located.field.scopes, null, context.store);
                } else {
                    missing = Engine.missingField(new ArrayList<>(), mpath, located.field.scopes, located.field.node, context.store);
                }
                Engine.report(run, missing, "required", Engine.missingParams(getName(), located.field.dependentOn));
            }
        } else {
            run.around = located.field.around;
            Position position = new Position(List.of(), located.field.mpath, located.field.scopes, null);
            position.listTitle = located.listTitle;
            // A value of an open object carries its key in its issues, as validating the whole value does.
            position.valueKey = openKeyOf(steps, located.field.mpath);
            located.validate.validate(located.value, run, position);
        }
        if (located != null && !located.field.excluded && located.whole != null) entriesAround(located.whole, run);
        // Last, once mutations have named their issues.
        Engine.translate(run, 0);
        return located;
    }

    /** Whether a source's step reaches a handle's: {@code []} every index, {@code *} every key. */
    private static boolean reaches(Paths.Step step, Paths.Step own) {
        switch (step.kind) {
            case ITEMS: return own.kind == Paths.Kind.ITEMS || own.kind == Paths.Kind.INDEX;
            case VALUES: return own.kind == Paths.Kind.VALUES || own.kind == Paths.Kind.KEY;
            case KEY: return own.kind == Paths.Kind.KEY && own.key.equals(step.key);
            default: return own.kind == Paths.Kind.INDEX && own.index == step.index;
        }
    }

    /** Whether this is a field's handle in a view taken at the schema's root, whose values are the whole input. */
    private boolean inRootView() {
        return !steps.isEmpty() && view != null && view.from == 0;
    }

    private static List<List<Paths.Step>> parseReads(List<String> reads) {
        List<List<Paths.Step>> parsed = new ArrayList<>();
        for (String read : reads) parsed.add(Paths.parse(read));
        return parsed;
    }

    /** The checks in code this handle runs, its sources' lookups first, then its refinements, its own or a field's share. */
    private List<Check> checks() {
        if (options == null || (options.getOptionSources().isEmpty() && options.getRefinements().isEmpty())) return List.of();
        List<Check> checks = new ArrayList<>();
        for (OptionSource source : options.getOptionSources()) {
            if (source.canLookup()) add(checks, source, CheckKind.LOOKUP, Paths.parse(source.getPath()), parseReads(source.getReads()));
        }
        for (Refinement refinement : options.getRefinements()) {
            add(checks, refinement, CheckKind.REFINE, Paths.parse(refinement.getPath()), parseReads(refinement.getReads()));
        }
        return checks;
    }

    private void add(List<Check> checks, Object owner, CheckKind kind, List<Paths.Step> ownerSteps, List<List<Paths.Step>> reads) {
        if (steps.isEmpty()) {
            checks.add(new Check(owner, kind, ownerSteps, reads));
            return;
        }
        // A field's handle carries the checks at or inside it. One that reads other fields needs the
        // whole input, which only a view from the schema's root holds, unless it reads only inside the
        // field, where the issues it is matched against are.
        boolean whole = inRootView();
        if (ownerSteps.size() < steps.size()) return;
        if (!whole) for (List<Paths.Step> read : reads) if (!startsWith(read, steps)) return;
        for (int index = 0; index < steps.size(); index++) {
            if (!reaches(ownerSteps.get(index), steps.get(index))) return;
        }
        List<List<Paths.Step>> inside = reads;
        if (!whole && !reads.isEmpty()) {
            inside = new ArrayList<>();
            for (List<Paths.Step> read : reads) inside.add(read.subList(steps.size(), read.size()));
        }
        checks.add(new Check(owner, kind, ownerSteps.subList(steps.size(), ownerSteps.size()), inside));
    }

    /** Whether steps start with the given ones, each the same: a key with the same key, an index with the same index, {@code []} with {@code []}. */
    static boolean startsWith(List<Paths.Step> steps, List<Paths.Step> start) {
        if (steps.size() < start.size()) return false;
        for (int at = 0; at < start.size(); at++) {
            Paths.Step step = start.get(at);
            Paths.Step other = steps.get(at);
            if (step.kind != other.kind) return false;
            if (step.kind == Paths.Kind.KEY && !step.key.equals(other.key)) return false;
            if (step.kind == Paths.Kind.INDEX && step.index != other.index) return false;
        }
        return true;
    }

    private static final class Target {
        final List<Object> path;
        final Object value;

        Target(List<Object> path, Object value) {
            this.path = path;
            this.value = value;
        }
    }

    /** The concrete paths a check's steps reach in a value, with the value at each. */
    private static void expand(Object value, List<Paths.Step> steps, int index, List<Object> path, List<Target> found) {
        if (value == ConditionReader.ABSENT) return;
        if (index == steps.size()) {
            found.add(new Target(path, value));
            return;
        }
        Paths.Step step = steps.get(index);
        if (step.kind == Paths.Kind.ITEMS) {
            List<?> list = Json.list(value);
            if (list != null) for (int at = 0; at < list.size(); at++) expand(list.get(at), steps, index + 1, Engine.append(path, at), found);
            return;
        }
        if (step.kind == Paths.Kind.VALUES) {
            Map<String, Object> map = Json.map(value);
            if (map != null) for (Map.Entry<String, Object> entry : map.entrySet()) {
                expand(entry.getValue(), steps, index + 1, Engine.append(path, entry.getKey()), found);
            }
            return;
        }
        if (step.kind == Paths.Kind.INDEX) {
            List<?> list = Json.list(value);
            if (list != null && step.index < list.size()) expand(list.get(step.index), steps, index + 1, Engine.append(path, step.index), found);
            return;
        }
        Map<String, Object> map = Json.map(value);
        if (map != null && map.containsKey(step.key)) expand(map.get(step.key), steps, index + 1, Engine.append(path, step.key), found);
    }

    /** Whether a lookup found a choice: anything but null, false and an empty Optional. */
    private static boolean found(Object answer) {
        if (answer instanceof Optional) return ((Optional<?>) answer).isPresent();
        return answer != null && !Boolean.FALSE.equals(answer);
    }

    private static Object unwrap(Object answer) {
        return answer instanceof Optional ? ((Optional<?>) answer).orElse(null) : answer;
    }

    /** One check at one place, with the slot its issues go to. */
    private static final class Job {
        final Check check;
        final Target target;
        final List<SchemaIssue> slot;

        Job(Check check, Target target, List<SchemaIssue> slot) {
            this.check = check;
            this.target = target;
            this.slot = slot;
        }
    }

    /**
     * Runs a place's checks from one on, until one fails. A check that answers later is waited for before the next
     * starts. Null when every check answered at once.
     */
    @SuppressWarnings("unchecked")
    private CompletableFuture<?> runPlace(List<Job> place, int from, Run run, Located located, CheckInfo info, AtomicBoolean stopped) {
        for (int at = from; at < place.size(); at++) {
            Job job = place.get(at);
            Check check = job.check;
            Object outcome;
            try {
                outcome = check.kind == CheckKind.REFINE
                    ? ((Refinement) check.owner).run(job.target.value, info)
                    : ((OptionSource) check.owner).runLookup(job.target.value, info);
            } catch (RuntimeException failed) {
                broke(check, failed, stopped);
                reportCheck(run, located, job.slot, "refineError", check, job.target.path, null);
                return null;
            }
            if (outcome instanceof CompletionStage) {
                int next = at + 1;
                return ((CompletionStage<?>) outcome).toCompletableFuture().handle((answer, error) -> {
                    if (error != null) {
                        broke(check, error, stopped);
                        reportCheck(run, located, job.slot, "refineError", check, job.target.path, null);
                        return null;
                    }
                    if (settle(run, located, job, answer) && !stopped.get()) return runPlace(place, next, run, located, info, stopped);
                    return null;
                }).thenCompose(more -> more == null ? CompletableFuture.completedFuture(null) : (CompletableFuture<Object>) more);
            }
            if (!settle(run, located, job, outcome)) return null;
        }
        return null;
    }

    /** Reports what a check's answer says, and whether it passed. */
    private boolean settle(Run run, Located located, Job job, Object answer) {
        Check check = job.check;
        if (passes(check.kind, answer)) return true;
        Map<String, Object> given = check.kind == CheckKind.REFINE && answer instanceof CheckResult ? ((CheckResult) answer).getParams() : null;
        // An issue's params hold JSON values only, so every SDK and a server's response can carry them.
        String stray = given == null ? null : notJson(given, "", 0);
        if (stray != null) {
            String owner = check.owner instanceof Refinement ? ((Refinement) check.owner).getKey() : ((OptionSource) check.owner).getKey();
            broke(check, new IllegalArgumentException("Check \"" + owner + "\" gave params that hold more than JSON values, at " + stray + "."), null);
            reportCheck(run, located, job.slot, "refineError", check, job.target.path, null);
            return false;
        }
        reportCheck(run, located, job.slot, failure(check.kind), check, job.target.path, given);
        return false;
    }

    private CompletableFuture<SchemaResult> runChecks(Object original, Object plain, Object read, Map<String, Object> given,
            Run run, Located located, List<Check> checks) {
        Map<String, Object> contextValue = run.sources().info.getContext();
        List<SchemaIssue> ruleIssues = new ArrayList<>(run.issues);
        // In a view from the root, a field's checks see the whole input with the value in its place,
        // as they would validating the schema, and the issues of the fields they read hold them back.
        boolean whole = inRootView();
        Object input = located.input;
        // A check runs only for a field the value's rules have now, so none runs in a variant the context does not
        // offer, as none runs behind a rule issue.
        Store.Walk applies = new Store.Walk(located.value, 0, Views.adjuster(context.store, run.match, false));
        List<SchemaIssue> readIssues = null;
        CheckInfo info = new CheckInfo(input, contextValue);
        // A list can have as many issues as it has places to check, so a place finds its own without looking at each.
        Paths.PathTree refused = new Paths.PathTree();
        for (SchemaIssue issue : ruleIssues) refused.add(issue.getPath());
        // Each check's issues keep their place, whatever order answers arrive in.
        List<List<SchemaIssue>> slots = new ArrayList<>();
        List<CompletableFuture<?>> pending = new ArrayList<>();
        // Set once the validation is cancelled, since a check that fails then says nothing.
        AtomicBoolean stopped = new AtomicBoolean();
        // What runs for each place a check's path reaches, in the order the checks are given.
        Map<String, List<Job>> places = new java.util.LinkedHashMap<>();

        for (Check check : checks) {
            // An issue in a field the check reads holds back every target, so it is looked for once.
            if (!check.reads.isEmpty()) {
                if (readIssues == null) readIssues = whole ? rootRuleIssues(input, given) : ruleIssues;
                if (reportsAny(readIssues, check.reads)) continue;
            }
            List<Target> targets = new ArrayList<>();
            // A check sees what the rules do, so none runs for a field that is excluded or blank.
            if (!located.field.excluded) expand(located.value, check.steps, 0, new ArrayList<>(), targets);
            for (Target target : targets) {
                if (refused.reaches(target.path)) continue;
                if (!target.path.isEmpty()) {
                    Store.Location field = Store.locate(context.store, located.field.node, Paths.stepsOf(target.path), located.field.mpath,
                        located.field.scopes, applies);
                    if (field == null || field.excluded) continue;
                }
                List<SchemaIssue> slot = new ArrayList<>();
                slots.add(slot);
                places.computeIfAbsent(Json.stringify(target.path), place -> new ArrayList<>()).add(new Job(check, target, slot));
            }
        }

        // Checks on one place run in order and stop at the first that fails, so a typo the first finds is never
        // sent to the API the second asks. Places run side by side.
        for (List<Job> place : places.values()) {
            CompletableFuture<?> chain = runPlace(place, 0, run, located, info, stopped);
            if (chain != null) pending.add(chain);
        }

        Supplier<SchemaResult> finish = () -> {
            List<SchemaIssue> issues = new ArrayList<>(ruleIssues);
            for (List<SchemaIssue> slot : slots) issues.addAll(slot);
            return result(original, plain, read, issues);
        };
        // Checks that answered at once have nothing left to wait for.
        if (pending.isEmpty()) return CompletableFuture.completedFuture(finish.get());
        CompletableFuture<SchemaResult> result = CompletableFuture.allOf(pending.toArray(new CompletableFuture[0]))
            .thenApply(done -> finish.get());
        // Cancelling the validation stops waiting for the checks. It does not reach the application's own work.
        result.whenComplete((done, error) -> {
            if (result.isCancelled()) {
                stopped.set(true);
                for (CompletableFuture<?> future : pending) future.cancel(true);
            }
        });
        return result;
    }

    /**
     * Where a check's params hold more than JSON values, such as a date, an object of another class or a number
     * that is not finite, as a path from the params, or null where they hold JSON values only.
     */
    private static String notJson(Object value, String at, int depth) {
        if (value == null || value instanceof String || value instanceof Boolean) return null;
        if (value instanceof Number) {
            double number = ((Number) value).doubleValue();
            return Double.isNaN(number) || Double.isInfinite(number) ? at : null;
        }
        if (depth > 64) return at;
        if (value instanceof List) {
            for (Object item : (List<?>) value) {
                String found = notJson(item, at, depth + 1);
                if (found != null) return found;
            }
            return null;
        }
        if (!(value instanceof Map)) return at;
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
            if (!(entry.getKey() instanceof String)) return at;
            String found = notJson(entry.getValue(), at.isEmpty() ? (String) entry.getKey() : at, depth + 1);
            if (found != null) return found;
        }
        return null;
    }

    /** A check that threw or completed exceptionally says why once per datafile, unless cancelling made it. */
    private void broke(Check check, Throwable error, AtomicBoolean stopped) {
        if (stopped != null && stopped.get()) return;
        Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
        String owner = check.owner instanceof Refinement ? ((Refinement) check.owner).getKey() : ((OptionSource) check.owner).getKey();
        String at = check.owner instanceof Refinement ? ((Refinement) check.owner).getPath() : ((OptionSource) check.owner).getPath();
        context.store.checkFailed(key, owner, at, cause);
    }

    private static boolean reportsAny(List<SchemaIssue> issues, List<List<Paths.Step>> reads) {
        for (List<Paths.Step> read : reads) {
            for (SchemaIssue issue : issues) if (Paths.matchesSteps(issue.getPath(), read)) return true;
        }
        return false;
    }

    /** A refinement passes with {@code true}, and a lookup when it finds a choice, which {@code enum} reports otherwise. */
    private static boolean passes(CheckKind kind, Object answer) {
        return kind == CheckKind.REFINE ? Boolean.TRUE.equals(answer) || (answer instanceof CheckResult && ((CheckResult) answer).passed())
            : found(answer);
    }

    private static String failure(CheckKind kind) {
        return kind == CheckKind.REFINE ? "refine" : "enum";
    }

    /** The schema's own rules on a whole input, untranslated, for knowing which fields have issues. */
    private List<SchemaIssue> rootRuleIssues(Object input, Map<String, Object> given) {
        Resolver.Resolved root = context.store.resolve(key);
        if (root == null) return List.of();
        return evaluated(given, base -> {
            Run run = base.untranslated();
            root.validate.validate(input, run, new Position(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), null));
            return run.issues;
        });
    }

    private void reportCheck(Run run, Located located, List<SchemaIssue> slot, String code, Check check, List<Object> at,
            Map<String, Object> given) {
        // Answers can arrive on other threads, and the run, its matcher and its list are not theirs to share.
        synchronized (run) {
            report(run, located, slot, code, check, at, given);
        }
    }

    private void report(Run run, Located located, List<SchemaIssue> slot, String code, Check check, List<Object> at,
            Map<String, Object> given) {
        Resolver resolve = context.store;
        // The field as the value's mutations leave it, as the rules' issues name it, so one a mutation adds has its title.
        List<Paths.Step> inside = Paths.stepsOf(at);
        Store.Walk walk = new Store.Walk(located.value, 0, Views.adjuster(resolve, run.match, false));
        Store.Location field = Store.locate(resolve, located.field.node, inside, located.field.mpath, located.field.scopes, walk);
        String listTitle = listTitleOf(located.field.node, inside, walk);
        if (listTitle == null && at.stream().allMatch(Integer.class::isInstance)) listTitle = located.listTitle;
        Messages.Lookup lookup;
        String openKey = null;
        if (field != null) {
            String title = Engine.titleOf(field.node, resolve);
            lookup = new Messages.Lookup(field.mpath, field.scopes, title != null ? title : listTitle, null);
            List<Paths.Step> whole = new ArrayList<>(steps);
            whole.addAll(inside);
            openKey = openKeyOf(whole, field.mpath);
        } else {
            List<String> mpath = new ArrayList<>(located.field.mpath);
            for (Object part : at) mpath.add(String.valueOf(part));
            lookup = new Messages.Lookup(mpath, located.field.scopes, null, null);
        }
        String ownerKey = check.owner instanceof Refinement ? ((Refinement) check.owner).getKey() : ((OptionSource) check.owner).getKey();
        String ownerMessage = check.owner instanceof Refinement ? ((Refinement) check.owner).getMessage() : ((OptionSource) check.owner).getMessage();
        String own = code.equals("refineError") ? null : ownerMessage;
        Map<String, Object> params = new java.util.LinkedHashMap<>();
        // What a refinement that failed gave for its message, never over refine or title.
        if (check.kind == CheckKind.REFINE && given != null) {
            for (Map.Entry<String, Object> each : given.entrySet()) {
                if (!each.getKey().equals("refine") && !each.getKey().equals("title")) params.put(each.getKey(), each.getValue());
            }
        }
        params.put(check.kind == CheckKind.REFINE ? "refine" : "optionSource", ownerKey);
        int before = run.issues.size();
        Position position = new Position(at, lookup.mpath, lookup.scopes, lookup.title);
        position.valueKey = openKey;
        Engine.report(run, position, code, params, own);
        Engine.translate(run, before);
        List<SchemaIssue> added = run.issues.subList(before, run.issues.size());
        slot.addAll(added);
        added.clear();
    }

    // Fields

    /** The handle for a field at a path, such as {@code address.city}, {@code items[].name} or {@code labels.*}. */
    public SchemaHandle field(String path) {
        return handle(path, () -> Paths.parse(path));
    }

    /** The handle for a list's row by its index, a whole number from 0, the same as {@code field("2")}. */
    public SchemaHandle field(int index) {
        // A row's index, as a path writes it, which every SDK holds in a 32 bit integer.
        if (index < 0 || index > 999999999) {
            throw new IllegalArgumentException("field takes a path as text, or a row's index as a whole number from 0 to 999999999, not " + index + ".");
        }
        return field(String.valueOf(index));
    }

    /**
     * The handle for one of an object's fields by its key, the same handle
     * {@code field} gives when the key reads as itself, and its own for a key such as
     * {@code a.b}, {@code *} or {@code 2024}, which a path would read otherwise.
     */
    SchemaHandle child(String key) {
        if (!key.isEmpty() && !key.equals("*") && !Paths.isIndex(key) && key.indexOf('.') < 0 && key.indexOf('[') < 0
                && key.indexOf(']') < 0) {
            return field(key);
        }
        return handle("\u0000" + key, () -> List.of(Paths.Step.key(key)));
    }

    private SchemaHandle handle(String id, Supplier<List<Paths.Step>> more) {
        SchemaHandle field = fields().get(id);
        if (field == null) {
            SchemaHandle base = this.base != null ? this.base : this;
            List<Paths.Step> next = new ArrayList<>(steps);
            next.addAll(more.get());
            // The handle the fields are asked from keeps each by its path, so `field("rows").field(1)` is the
            // one `field("rows.1")` gives. A path too long to hold anything is not written out.
            String path = next.size() > Paths.MAX_PATH_STEPS ? null
                : Paths.formatSteps(next.subList(base.steps.size(), next.size()));
            field = path == null ? null : base.fields().get(path);
            if (field == null) {
                field = new SchemaHandle(context, key, options, Collections.unmodifiableList(next), view, base);
                if (path != null) field = base.keep(path, field);
            }
            field = keep(id, field);
        }
        return field;
    }

    private Map<String, SchemaHandle> fields() {
        Map<String, SchemaHandle> found = handles;
        if (found == null) {
            synchronized (this) {
                if (handles == null) handles = new ConcurrentHashMap<>();
                found = handles;
            }
        }
        return found;
    }

    /**
     * Keeps a field's handle, and answers the one kept. A long lived handle can be asked for any row a request
     * names, so what it keeps is bounded, and a path a request names can be of any length, so only short ones are.
     */
    private SchemaHandle keep(String id, SchemaHandle field) {
        if (id.length() > Paths.MAX_KEPT_LENGTH) return field;
        Map<String, SchemaHandle> kept = fields();
        if (kept.size() >= MAX_FIELD_HANDLES) kept.clear();
        SchemaHandle existing = kept.putIfAbsent(id, field);
        return existing != null ? existing : field;
    }

    /**
     * The same handle with an input, such as the values a form has so far: its
     * members describe the rules with every mutation whose conditions match that
     * input, and the context, applied at every depth. It answers for the input as it
     * is now, so make another when a value changes rather than changing the object
     * it was given. A view made from a view keeps its context, under the one given.
     */
    public SchemaHandle withInput(Object input) {
        return withInput(input, null);
    }

    /** As {@link #withInput(Object)}, under a context merged over the instance's. */
    public SchemaHandle withInput(Object input, Map<String, Object> context) {
        Map<String, Object> merged = view != null && view.context != null ? Json.merge(view.context, context) : context;
        Object plain = Json.plain(input);
        // A field of a view keeps the view's whole input, with this field's value replaced, so the mutations
        // around it still see the rest. One that names no single place starts at itself.
        if (view != null) {
            List<Paths.Step> inside = steps.subList(view.from, steps.size());
            boolean placed = true;
            for (Paths.Step step : inside) placed = placed && (step.kind == Paths.Kind.KEY || step.kind == Paths.Kind.INDEX);
            if (placed && Views.canPlace(view.values, inside)) {
                return new SchemaHandle(this.context, key, options, steps, new View(Views.place(view.values, inside, plain), merged, view.from));
            }
        }
        return new SchemaHandle(this.context, key, options, steps, new View(plain, merged, steps.size()));
    }

    // What the rules describe

    /** What a view's handles share, made again once the datafile or the context has changed. */
    private ViewShared sharedOf(View view, Object entry) {
        Store store = context.store;
        long changes = store.contextVersion();
        int generation = store.edition();
        ViewShared shared = view.shared;
        if (shared == null || shared.entry != entry || shared.context != changes || shared.generation != generation) {
            shared = new ViewShared(entry, changes, generation);
            view.shared = shared;
        }
        return shared;
    }

    /** A view's values as its rules read them, read once for all its handles. */
    private Object valuesOf(View view, Object root, Views.Adjust adjust) {
        Store store = context.store;
        if (!factsOf(root).readsInput()) return view.values;
        ViewShared shared = sharedOf(view, root);
        Object[] read = shared.read;
        if (read == null) {
            read = new Object[] {readView(root, view.values, new Reading(adjust, store), view.from)};
            shared.read = read;
        }
        return read[0];
    }

    /**
     * The node this handle describes, in a view with the matching mutations applied at every depth, and
     * whether the object it sits in requires it. With {@code open}, it keeps every variant, whichever
     * one the view's values say.
     */
    private Described describe(View view, boolean reads, boolean open, Object entry) {
        Store store = context.store;
        if (entry == null) return null;
        Object rootNode = entry;
        if (view == null) {
            Store.Facts facts = factsOf(rootNode);
            java.util.function.Function<Store.Scope, Described> described = scope -> {
                Store.Walk walk = plainWalk(facts, scope);
                Store.Location field = Store.locate(store, rootNode, steps, List.of(), List.of(), walk);
                if (field == null) return null;
                if (!reads && walk == null) return withReadOnly(new Described(field.node, field.required, field.excluded, ConditionReader.ABSENT), field);
                Views.Adjust adjust = walk != null ? walk.adjust : (node, value) -> node;
                Keywords.Reader read = reads ? scope.reader() != null ? scope.reader() : NOTHING_READ : null;
                return withReadOnly(new Described(
                    Views.resolveTree(field.node, ConditionReader.ABSENT, adjust, store, read, null, true, new ArrayList<>()),
                    field.required, field.excluded, ConditionReader.ABSENT), field);
            };
            // What its keywords read, and the mutations that read the context alone, follow the context
            // around it, with no condition that reads the input matched.
            return reads || facts.contextMutates() ? store.read(key, null, described) : described.apply(null);
        }
        // A view's mutations match in the schema's evaluation, with the view's context.
        return store.read(key, view.context, scope -> {
            Views.Adjust adjust = Views.adjustOnce(Views.adjuster(store, scope), sharedOf(view, rootNode).adjusted);
            Store.Location field = Store.locate(store, rootNode, steps, List.of(), List.of(),
                new Store.Walk(valuesOf(view, rootNode, adjust), view.from, adjust));
            if (field == null) return null;
            Keywords.Reader read = reads ? scope.reader() != null ? scope.reader() : NOTHING_READ : null;
            return withReadOnly(new Described(Views.resolveTree(field.node, field.value, adjust, store, read, field.around, open || field.open,
                new ArrayList<>()), field.required, field.excluded, field.value), field);
        });
    }

    /**
     * What a member derives from the node, kept until any schema changes, since a field's can come
     * from a referenced schema. A view's is kept until the context or sticky values change too, since
     * its mutations' conditions read them, and so is that of a schema whose keywords do.
     */
    @SuppressWarnings("unchecked")
    private <T> T derive(String kind, Function<Described, T> make, T otherwise) {
        return derive(kind, make, otherwise, true);
    }

    /**
     * With {@code describes} false, the member reads the schema as written, so what a view describes is
     * never worked out for it.
     */
    @SuppressWarnings("unchecked")
    private <T> T derive(String kind, Function<Described, T> make, T otherwise, boolean describes) {
        Store store = context.store;
        Object entry = store.entry(key);
        if (entry == null) return otherwise;
        // Never the revision, which a datafile that changes a schema need not move.
        int generation = store.edition();
        boolean reads = factsOf(entry).readsValues();
        Long contextVersion = view != null || reads || factsOf(entry).contextMutates() ? store.contextVersion() : null;
        Memo current = memo;
        if (current == null || current.entry != entry || current.generation != generation
                || !java.util.Objects.equals(current.contextVersion, contextVersion)) {
            current = new Memo(entry, generation, contextVersion);
            memo = current;
        }
        Object made = current.made.get(kind);
        if (made == null) {
            Object[] described = current.described;
            if (described == null && describes) {
                described = new Object[] {describe(view, reads, false, entry)};
                current.described = described;
            }
            made = make.apply(described == null ? null : (Described) described[0]);
            if (made == null) made = NULL;
            Object existing = current.made.putIfAbsent(kind, made);
            if (existing != null) made = existing;
        }
        return made == NULL ? null : (T) made;
    }

    private static final Object NULL = new Object();

    /** The node a handle describes, or null for a handle whose schema or field the datafile lacks. */
    private static Object nodeOf(Described described) {
        return described == null ? null : described.node;
    }

    /** The fields, relative to this handle, that its mutations' and issues' conditions read. */
    public List<String> getReads() {
        List<String> own = derive("reads", described -> Collections.unmodifiableList(Views.readsOf(written(), context.store)), List.of(), false);
        List<String> extra = new ArrayList<>();
        for (CheckPaths check : checkPaths()) {
            for (List<Paths.Step> each : check.reads) {
                String read = Dependents.canonicalRead(each);
                if (!own.contains(read) && !extra.contains(read)) extra.add(read);
            }
        }
        if (extra.isEmpty()) return own;
        List<String> all = new ArrayList<>(own);
        all.addAll(extra);
        return Collections.unmodifiableList(all);
    }

    /**
     * The field each check of the schema's handle is on, and what it says it reads. Paths are read once and kept
     * until the options, which only take more, hold another check.
     */
    private List<CheckPaths> checkPaths() {
        if (!steps.isEmpty() || options == null) return List.of();
        List<CheckPaths> kept = checkPaths;
        if (kept != null && kept.size() == options.getOptionSources().size() + options.getRefinements().size()) return kept;
        List<CheckPaths> found = new ArrayList<>();
        for (OptionSource source : options.getOptionSources()) found.add(new CheckPaths(source.getPath(), source.getReads()));
        for (Refinement refinement : options.getRefinements()) found.add(new CheckPaths(refinement.getPath(), refinement.getReads()));
        checkPaths = found;
        return found;
    }

    /**
     * The fields, relative to this handle, whose rules read the field at {@code path}, so a form
     * validates them again when it changes: where a mutation's or an issue entry's conditions read it,
     * the fields that mutation changes and the field that entry reports at, matching now or not. A
     * field told of what is inside it, such as a list whose items may not repeat, is one of what is
     * inside. A row's path, such as {@code items.2.room}, gives that row's fields,
     * {@code items.2.price}, and a key of an open object that key's.
     */
    public List<String> getDependents(String path) {
        List<Paths.Step> own = Paths.parse(path);
        // No form holds a field so deep, so a path a request makes up costs nothing.
        if (own.size() > Paths.MAX_PATH_STEPS) return new ArrayList<>();
        Dependents known = derive("dependents", described -> Dependents.dependentsOf(written(), context.store), null, false);
        List<Paths.Step> general = Store.withOpenKeys(context.store, written(), own);
        String read = Dependents.canonicalRead(general);
        Set<String> list = known == null ? new LinkedHashSet<>() : named(known.index, own, general, read);
        // What a check in code or an option source reads makes its field one to validate again, named as the check
        // names it. One that reads its own field across rows or keys, such as a unique email, makes the fields of
        // the others dependents. A check can name any one row or key, which a schema's rules cannot, so its paths
        // are compared by step.
        List<CheckPaths> checks = checkPaths();
        if (checks.isEmpty()) return new ArrayList<>(list);
        List<List<Paths.Step>> changed = parsed(list);
        List<List<Paths.Step>> reached = known == null ? List.of() : parsed(named(known.reaching, own, general, read));
        // Asked for every row or key at once, the field of the others is the field itself.
        String others = null;
        for (Paths.Step step : own) {
            if (step.kind == Paths.Kind.ITEMS || step.kind == Paths.Kind.VALUES) others = read;
        }
        for (CheckPaths check : checks) {
            String target = check.target;
            if (list.contains(target) || (startsWith(check.steps, own) && !target.equals(others))) continue;
            boolean depends = (check.steps.size() < own.size() && meets(check.steps, own)) || waitsFor(check.steps, changed, reached);
            for (List<Paths.Step> each : check.reads) depends = depends || meets(each, own) || waitsFor(each, changed, reached);
            if (depends) list.add(target);
        }
        return new ArrayList<>(list);
    }

    /** What an index says to validate again for the field at {@code own}, placed by its rows and keys. */
    private static Set<String> named(Map<String, Set<String>> index, List<Paths.Step> own, List<Paths.Step> general, String read) {
        Set<String> list = new LinkedHashSet<>();
        if (index.isEmpty()) return list;
        String self = Paths.formatSteps(own);
        for (String dependent : placed(index, read, own)) {
            if (!dependent.equals(self)) list.add(dependent);
        }
        // A change inside what a rule reads changes what it reads, so what reads around this field is a dependent
        // too, the nearest first and never the whole value. Only the prefixes are looked up, not the whole index.
        List<String> beside = new ArrayList<>();
        for (int length = own.size() - 1; length > 0; length--) {
            beside.addAll(placed(index, Dependents.canonicalRead(general.subList(0, length)), own));
        }
        // A change here changes everything inside it, so what reads a field inside is a dependent too, except the
        // fields at or inside this one, which validating it covers.
        List<Paths.Step> canonical = Paths.parse(read);
        for (String key : index.keySet()) {
            if (within(key, read, canonical)) beside.addAll(placed(index, key, own));
        }
        for (String dependent : beside) {
            if (!startsWith(Paths.parse(dependent), own)) list.add(dependent);
        }
        return list;
    }

    private static List<String> placed(Map<String, Set<String>> index, String key, List<Paths.Step> own) {
        Set<String> targets = index.get(key);
        if (targets == null) return List.of();
        List<String> placed = new ArrayList<>(targets.size());
        for (String target : targets) placed.add(Dependents.placeDependent(target, key, own));
        return placed;
    }

    private static List<List<Paths.Step>> parsed(Set<String> paths) {
        List<List<Paths.Step>> parsed = new ArrayList<>(paths.size());
        for (String path : paths) parsed.add(Paths.parse(path));
        return parsed;
    }

    /**
     * Whether a check waits for a change. It does while a field it reads, or its own, is malformed, so what changes
     * the rules there changes its answer.
     */
    private static boolean waitsFor(List<Paths.Step> steps, List<List<Paths.Step>> changed, List<List<Paths.Step>> reached) {
        for (List<Paths.Step> field : changed) if (field.size() >= steps.size() && meets(steps, field)) return true;
        for (List<Paths.Step> field : reached) if (meets(steps, field)) return true;
        return false;
    }

    /** Whether steps lead to, around or inside what others do, where {@code []} is every index and {@code *} every key. */
    private static boolean meets(List<Paths.Step> steps, List<Paths.Step> others) {
        for (int at = 0; at < steps.size() && at < others.size(); at++) {
            if (!reaches(steps.get(at), others.get(at)) && !reaches(others.get(at), steps.get(at))) return false;
        }
        return true;
    }

    private static boolean within(String inner, String read, List<Paths.Step> canonical) {
        return inner.length() > read.length() && inner.startsWith(read) && (inner.charAt(read.length()) == '.' || inner.charAt(read.length()) == '[')
            && startsWith(Paths.parse(inner), canonical);
    }

    /**
     * Every field required now, relative to this handle, under the mutations that match its input and
     * context, inside the objects and rows the input holds, by dots with each row's index, and those
     * of them without a value. It describes, and validates nothing. Without an input, the fields the
     * value itself requires, all missing.
     */
    public SchemaProgress getProgress() {
        return derive("progress", described -> {
            Store store = context.store;
            Resolver.Resolved root = store.resolve(key);
            if (root == null) return SchemaProgress.NONE;
            return store.read(key, view == null ? null : view.context, scope -> {
                Views.Adjust matching = Views.adjuster(store, scope);
                Views.Adjust adjust = view != null ? Views.adjustOnce(matching, sharedOf(view, root.node).adjusted) : matching;
                Store.Walk walk = view == null ? null : new Store.Walk(valuesOf(view, root.node, adjust), view.from, adjust);
                Store.Location field = Store.locate(store, root.node, steps, List.of(), List.of(), walk);
                if (field == null) return SchemaProgress.NONE;
                return Views.progressOf(field.node, view != null ? field.value : new LinkedHashMap<String, Object>(), adjust, store, scope.reader() != null ? scope.reader() : NOTHING_READ);
            });
        }, SchemaProgress.NONE, false);
    }

    /** Whether the field does not apply now, itself or with one it sits in: not judged, and not sent. */
    public boolean isExcluded() {
        return derive("excluded", described -> described != null && described.excluded, false);
    }

    /**
     * In a view, its input as the rules read it, before validating: without what is excluded or blank,
     * with text trimmed where the schema says, such as for a draft. Null outside a view, and for a field
     * that is not there.
     */
    public Object getPayload() {
        Object payload = derive("payload", described -> described == null ? null : described.value, null);
        return payload == ConditionReader.ABSENT ? null : payload;
    }

    /** The hash the build wrote for the schema, or null when the datafile has no such schema. */
    public String getHash() {
        Map<String, Object> entry = context.store.entry(key);
        return entry == null ? null : Json.string(entry.get("hash"));
    }

    /** Text that changes whenever the same value could validate otherwise. */
    public String getVersion() {
        Store store = context.store;
        Object version = store.contextualVersion(key, view == null ? null : view.context);
        return version instanceof String ? (String) version : String.valueOf(store.api.getRevision());
    }

    private static Described withReadOnly(Described described, Store.Location field) {
        described.readOnly = field.readOnly;
        return described;
    }

    /**
     * Its annotations, over those of a schema its field references, with {@code readOnly} where an object it sits
     * in is read only.
     */
    public Map<String, Object> getAnnotations() {
        return derive("annotations", described -> {
            Map<String, Object> own = Derived.annotations(nodeOf(described), context.store);
            if (described == null || !described.readOnly || Boolean.TRUE.equals(own.get("readOnly"))) return own;
            Map<String, Object> marked = new LinkedHashMap<>(own);
            marked.put("readOnly", true);
            return Collections.unmodifiableMap(marked);
        }, Map.of());
    }

    /** The keys of an object's fields, in its {@code order}. */
    List<String> getFieldKeys() {
        return derive("fieldKeys", described -> Derived.fieldKeys(nodeOf(described), context.store), List.of());
    }

    /** An object's fields' handles, in its {@code order}, or none for any other value. */
    public List<SchemaHandle> getFields() {
        List<SchemaHandle> fields = new ArrayList<>();
        for (String field : getFieldKeys()) fields.add(child(field));
        return Collections.unmodifiableList(fields);
    }

    /** The HTML validation attributes its rules imply, with {@code required} from the object it sits in. */
    public FieldConstraints getConstraints() {
        return derive("constraints",
            described -> Derived.constraints(nodeOf(described), described != null && described.required, context.store), FieldConstraints.NONE);
    }

    /** An object's fields' constraints by dot path, such as {@code address.city}, or none for any other value. */
    public Map<String, FieldConstraints> getFieldConstraints() {
        return derive("fieldConstraints", described -> Derived.fieldConstraints(nodeOf(described), context.store), Map.of());
    }

    /** The choices the field allows, in the order its rules list them, empty when it lists none. */
    public List<SchemaOption> getOptions() {
        return derive("options", described -> Derived.options(nodeOf(described), context.store), List.of());
    }

    /** An object's fields' choices by dot path, for the fields that list some. */
    public Map<String, List<SchemaOption>> getFieldOptions() {
        return derive("fieldOptions", described -> Derived.fieldOptions(nodeOf(described), context.store), Map.of());
    }

    /** The schema's own choice for a value, or null. */
    public SchemaOption option(Object value) {
        Object plain = Json.plain(value);
        for (SchemaOption option : getOptions()) if (Json.same(option.getValue(), plain)) return option;
        return null;
    }

    /** What the rules say the field renders as, for choosing an input, or null for a {@code oneOf} of shapes. */
    public RenderAs getRenderAs() {
        return derive("renderAs", described -> Derived.renderAs(nodeOf(described), context.store), null);
    }

    // What a form starts with

    /** A copy of a value from the datafile, which every handle shares, for a form to change. */
    private static Object copied(Object value) {
        if (value instanceof List) {
            List<Object> copy = new ArrayList<>();
            for (Object item : (List<?>) value) copy.add(copied(item));
            return copy;
        }
        if (value instanceof Map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            ((Map<?, ?>) value).forEach((name, item) -> copy.put(String.valueOf(name), copied(item)));
            return copy;
        }
        return value;
    }

    /** The values a form starts with: each field's {@code default}, with no saved record. */
    public Object startingValues() {
        return startingValues(null, null);
    }

    /** The values a form starts with: what {@code saved} holds, then each field's {@code default} for the keys it lacks. */
    public Object startingValues(Object saved) {
        return startingValues(saved, null);
    }

    /**
     * The values a form starts with: what a saved record holds, then each field's {@code default} for
     * the keys it lacks, with a key the schema does not have left out. A field saved as null starts
     * empty rather than from its default. A default can follow what another field starts with, as its
     * mutation says, so they are read again under the values they gave until they give the same.
     * Changes nothing it is given, and checks nothing.
     */
    public Object startingValues(Object saved, Map<String, Object> context) {
        // Nothing says which of a record's keys are the schema's before a datafile has it.
        if (this.context.store.entry(key) == null) return new LinkedHashMap<String, Object>();
        Object record = saved == null ? ConditionReader.ABSENT : Json.plain(saved);
        List<String> above = steps.isEmpty() ? List.of(key) : List.of();
        Object values = withInput(record == ConditionReader.ABSENT ? null : record, context).start(record, above, false, false);
        for (int round = 1; round < MAX_STARTING_ROUNDS; round++) {
            Object next = withInput(values == ConditionReader.ABSENT ? null : values, context).start(record, above, false, false);
            if (Json.same(next == ConditionReader.ABSENT ? null : next, values == ConditionReader.ABSENT ? null : values)) break;
            values = next;
        }
        if (values == ConditionReader.ABSENT) return getRenderAs() == RenderAs.OBJECT ? new LinkedHashMap<String, Object>() : null;
        return values;
    }

    /**
     * What this field starts with, from its saved value or its default, or {@link ConditionReader#ABSENT}
     * for neither. {@code above} holds the schemas it sits in, by key. One that comes back to itself, such
     * as a tree, starts one level deep where nothing is saved, with what a default {@code written} in it
     * holds left as it is, and goes no deeper than validating does where it is saved.
     */
    private Object start(Object saved, List<String> above, boolean written, boolean optional) {
        List<String> references = derive("references", described -> Views.referencesOf(nodeOf(described), context.store), List.of());
        if (written || saved == ConditionReader.ABSENT) {
            for (String reference : references) if (above.contains(reference)) return saved;
        }
        if (above.size() >= Engine.MAX_REFERENCE_DEPTH) return saved;
        List<String> inside = new ArrayList<>(above);
        inside.addAll(references);
        Map<String, Object> annotations = getAnnotations();
        Object given = saved == ConditionReader.ABSENT
            ? annotations.containsKey("default") ? copied(annotations.get("default")) : ConditionReader.ABSENT : saved;
        boolean isWritten = written || saved == ConditionReader.ABSENT;
        // Saved as nothing, which a form shows as an empty input, and never as the default.
        if (given == null) return ConditionReader.ABSENT;
        RenderAs renderAs = getRenderAs();
        if (renderAs == RenderAs.LIST && given instanceof List) {
            List<Object> rows = new ArrayList<>();
            List<?> list = (List<?>) given;
            for (int index = 0; index < list.size(); index++) {
                Object row = list.get(index);
                Object started = row == null ? null : field(String.valueOf(index)).start(row, inside, isWritten, false);
                rows.add(started == ConditionReader.ABSENT ? null : started);
            }
            return rows;
        }
        if (renderAs != RenderAs.OBJECT || (given != ConditionReader.ABSENT && !(given instanceof Map))) return given;

        Map<String, Object> values = new LinkedHashMap<>();
        // An object nothing was saved for starts only where the object around it requires it.
        Map<String, FieldConstraints> constraints = getFieldConstraints();
        List<String> keys = getFieldKeys();
        for (String name : keys) keep(values, name, Store.childValue(given, name), true, inside, isWritten, constraints);
        // Any other key is one the schema allows, or one it would refuse the whole form for. Somebody added it,
        // so it stays whatever it holds.
        if (given instanceof Map && derive("open", described -> Derived.allowsOtherKeys(nodeOf(described), context.store), false)) {
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) given).entrySet()) {
                String name = String.valueOf(entry.getKey());
                if (!keys.contains(name)) keep(values, name, entry.getValue(), false, inside, isWritten, constraints);
            }
        }
        return given instanceof Map || (!optional && !values.isEmpty()) ? values : ConditionReader.ABSENT;
    }

    /**
     * Whether a saved value is an object that holds no value, as an untouched group does: empty, or with every
     * value blank as reading reads it. An excluded field's value is a value, since it starts with it for when it applies.
     */
    private boolean readsAsNothing(Object saved) {
        if (!(saved instanceof Map)) return false;
        if (((Map<?, ?>) saved).isEmpty()) return true;
        Store store = context.store;
        Object entry = store.entry(key);
        if (entry == null || !factsOf(entry).readsInput()) return false;
        Object node = derive("node", described -> nodeOf(described), null);
        Object read = new Reading((n, v) -> n, store, true).read(node, saved);
        return read instanceof Map && ((Map<?, ?>) read).isEmpty();
    }

    private void keep(Map<String, Object> values, String name, Object value, boolean listed, List<String> above,
            boolean written, Map<String, FieldConstraints> constraints) {
        boolean optional = listed && !(constraints.containsKey(name) && constraints.get(name).isRequired());
        SchemaHandle field = child(name);
        // An optional object saved with no value, as a form keeps an untouched group, starts as one nothing was
        // saved for, as validating reads it as absent.
        Object saved = optional && field.readsAsNothing(value) ? ConditionReader.ABSENT : value;
        Object own = saved == null ? ConditionReader.ABSENT : field.start(saved, above, written, optional);
        if (own != ConditionReader.ABSENT) values.put(name, own);
    }

    // Reading a form

    /**
     * Reads the names and texts a form posts, such as a servlet's {@code getParameterMap}, by the
     * schema's types, for {@link #validate} to check: names such as {@code address.city} or
     * {@code items[0].name} nest, a name given several times fills a list field, an empty text is
     * absent, or null for a nullable field, numbers and booleans are read from their text, and names the
     * schema does not describe are left out.
     */
    public Object fromFormData(Map<String, ?> data) {
        return fromFormData(data, null);
    }

    /** As above, under a context merged over the handle's, for the fields mutations bring for it. */
    public Object fromFormData(Map<String, ?> data, Map<String, Object> context) {
        return form(FormData.entries(data), context);
    }

    /** A raw {@code application/x-www-form-urlencoded} body, such as a request's, read in the order it was posted. */
    public Object fromFormData(String body) {
        return fromFormData(body, null);
    }

    /** A raw form body read by the schema's types, with a context. */
    public Object fromFormData(String body, Map<String, Object> context) {
        return form(FormData.entries(body), context);
    }

    /**
     * An ordered list of names and texts, each a {@code Map.Entry}, a two item {@code String[]} or a two item
     * list, as a form library hands them over. Anything else is an {@link IllegalArgumentException}.
     */
    public Object fromFormData(List<?> pairs) {
        return fromFormData(pairs, null);
    }

    /** Name and text pairs read by the schema's types, with a context. */
    public Object fromFormData(List<?> pairs, Map<String, Object> context) {
        return form(FormData.entries(pairs), context);
    }

    /**
     * What a form posted, read by the schema's types. It starts from no input at its own place, whatever a view
     * holds there, so a body reads the same however it is reached. Mutations can bring fields a form posts, such as
     * a variant for business accounts, and the variant a value chooses says how a field several share reads, so it
     * is read again under a view of what it read, until a reading comes back. Readings that go round stop at the
     * first one seen again.
     */
    private Object form(List<String[]> entries, Map<String, Object> given) {
        FormData.FormReading reading = withInput(ABSENT, given).readForm(entries, null);
        if (!context.store.facts(key).readsFormAgain()) return reading.value;
        List<String> seen = new ArrayList<>(List.of(Engine.textOf(reading.value)));
        for (int round = 1; round < MAX_STARTING_ROUNDS; round++) {
            reading = withInput(reading.value, given).readForm(entries, reading.rows);
            String text = Engine.textOf(reading.value);
            if (seen.contains(text)) break;
            seen.add(text);
        }
        return reading.value;
    }

    /**
     * What a form posted, read in this handle's view, whose input is the last reading: each name is found as
     * validating walks to it, under the mutations that match the last reading and the context, in the variant it
     * chooses. {@code rows} says where the last reading's rows sit.
     */
    private FormData.FormReading readForm(List<String[]> entries, FormData.Places rows) {
        Store store = context.store;
        Resolver.Resolved root = store.resolve(key);
        if (root == null) return new FormData.FormReading(new LinkedHashMap<String, Object>(), null);
        return store.read(key, view.context, scope -> {
            Views.Adjust adjust = Views.adjustOnce(Views.adjuster(store, scope), sharedOf(view, root.node).adjusted);
            Store.Location field = Store.locate(store, root.node, steps, List.of(), List.of(),
                new Store.Walk(valuesOf(view, root.node, adjust), view.from, adjust));
            if (field == null) return new FormData.FormReading(new LinkedHashMap<String, Object>(), null);
            Keywords.Reader read = store.facts(key).readsValues() ? scope.reader() != null ? scope.reader() : NOTHING_READ : null;
            return FormData.readEntries(field.node, entries, store, field.value, adjust, rows, read);
        });
    }

    // Option sources

    /**
     * The option source for this handle's field, the first whose path names it,
     * or names the items of the list it is, that can do what is asked.
     */
    private OptionSource source(boolean search) {
        if (options == null) return null;
        for (OptionSource source : options.getOptionSources()) {
            if (search ? !source.canSearch() : !source.canLookup()) continue;
            List<Paths.Step> sourceSteps = Paths.parse(source.getPath());
            boolean exact = sourceSteps.size() == steps.size();
            boolean holder = sourceSteps.size() == steps.size() + 1 && sourceSteps.get(steps.size()).kind == Paths.Kind.ITEMS;
            if (!exact && !holder) continue;
            boolean reached = true;
            for (int index = 0; index < steps.size(); index++) {
                if (!reaches(sourceSteps.get(index), steps.get(index))) { reached = false; break; }
            }
            if (reached) return source;
        }
        return null;
    }

    /** Whether an option source suggests choices for this field. */
    public boolean canSearch() {
        return source(true) != null;
    }

    /** As {@link #search(String, Map)}, with the instance's context. */
    public CompletableFuture<List<SchemaOption>> search(String query) {
        return search(query, null);
    }

    /** Suggestions from the field's option source for a query, empty without a source that searches. */
    public CompletableFuture<List<SchemaOption>> search(String query, Map<String, Object> context) {
        OptionSource source = source(true);
        if (source == null) return CompletableFuture.completedFuture(List.of());
        CheckInfo info = sourceInfo(context);
        Object outcome;
        try {
            outcome = source.runSearch(query, info);
        } catch (RuntimeException failed) {
            return CompletableFuture.failedFuture(failed);
        }
        CompletableFuture<?> answer = outcome instanceof CompletionStage
            ? ((CompletionStage<?>) outcome).toCompletableFuture() : CompletableFuture.completedFuture(outcome);
        return answer.thenApply(list -> {
            if (!(list instanceof List)) {
                throw new IllegalArgumentException("The search of option source `" + source.getKey() + "` must return a list.");
            }
            List<SchemaOption> suggestions = new ArrayList<>();
            for (Object item : (List<?>) list) {
                SchemaOption suggestion = toSuggestion(item);
                // An object without a `value`, such as `{ id, name }`, would vanish from the list unseen.
                if (suggestion == null) {
                    throw new IllegalArgumentException("The search of option source `" + source.getKey()
                        + "` must return values, or maps with a `value`.");
                }
                suggestions.add(suggestion);
            }
            return Collections.unmodifiableList(suggestions);
        });
    }

    private static SchemaOption toSuggestion(Object item) {
        if (item instanceof SchemaOption) return (SchemaOption) item;
        Object plain = Json.plain(item);
        if (!(plain instanceof Map)) return new SchemaOption(plain, null);
        Map<String, Object> map = Json.map(plain);
        return map.containsKey("value") ? new SchemaOption(map.get("value"), map) : null;
    }

    /** As {@link #lookup(Object, Map)}, with the instance's context. */
    public CompletableFuture<SchemaOption> lookup(Object value) {
        return lookup(value, null);
    }

    /** The choice for a value: the schema's own, or else the one the field's option source finds, or null. */
    public CompletableFuture<SchemaOption> lookup(Object value, Map<String, Object> context) {
        SchemaOption own = option(value);
        if (own != null) return CompletableFuture.completedFuture(own);
        OptionSource source = source(false);
        if (source == null) return CompletableFuture.completedFuture(null);
        Object plain = Json.plain(value);
        Object outcome;
        try {
            outcome = source.runLookup(plain, sourceInfo(context));
        } catch (RuntimeException failed) {
            return CompletableFuture.failedFuture(failed);
        }
        CompletableFuture<?> answer = outcome instanceof CompletionStage
            ? ((CompletionStage<?>) outcome).toCompletableFuture() : CompletableFuture.completedFuture(outcome);
        return answer.thenApply(found -> {
            if (!found(found)) return null;
            Object unwrapped = Json.plain(unwrap(found));
            return new SchemaOption(plain, unwrapped instanceof Map ? Json.map(unwrapped) : null);
        });
    }

    /** What a source's functions get: the view's input, read as the rules read it, and the context. */
    private CheckInfo sourceInfo(Map<String, Object> given) {
        Store store = context.store;
        Resolver.Resolved root = store.resolve(key);
        return store.read(key, contextFor(given), scope -> {
            Object input = null;
            if (view != null && root != null) {
                // A context of this call's own reads the input for this call alone.
                View used = given != null ? new View(view.values, view.context, view.from) : view;
                input = valuesOf(used, root.node, Views.adjuster(store, scope));
            }
            return new CheckInfo(input, scope.context());
        });
    }

    // Changes

    /**
     * Calls back when the handle's {@code version} changes: with a datafile that changes the schema, and with a
     * change of the context or sticky values its rules read. Until unsubscribed.
     */
    public FeaturevisorUnsubscribe subscribe(Runnable listener) {
        // Changes can be told from several threads, and each new version calls the listener once.
        AtomicReference<String> version = new AtomicReference<>(getVersion());
        return context.schemas.listen(() -> {
            String next = getVersion();
            if (!java.util.Objects.equals(version.getAndSet(next), next)) listener.run();
        });
    }

    @Override
    public String toString() {
        return "SchemaHandle{" + key + (steps.isEmpty() ? "" : " at " + getPath()) + "}";
    }
}

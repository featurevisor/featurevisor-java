package com.featurevisor.schemas;

import com.featurevisor.sdk.Evaluation;
import com.featurevisor.sdk.FeaturevisorUnsubscribe;
import com.featurevisor.sdk.PackageAnswer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A schema's handle, or a field's. Everything it does reads the current
 * datafile when it is used, so one handle stays right for the life of an
 * application, and handles are safe to share between threads.
 *
 * <pre>{@code
 * SchemaHandle signUp = schemas.get("signUp");
 * ValidationResult result = signUp.validate(request);
 * FieldConstraints email = signUp.field("email").getConstraints();
 * }</pre>
 */
public final class SchemaHandle {
    private enum CheckKind { REFINE, LOOKUP }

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

    /** A view's input and context, and the depth of the handle {@code withInput} was called on, where the input sits. */
    private static final class View {
        final Object values;
        final Map<String, Object> context;
        final int from;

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

    private static final class Located {
        final Validator validate;
        final Object node;
        final Messages.Lookup lookup;

        Located(Validator validate, Object node, Messages.Lookup lookup) {
            this.validate = validate;
            this.node = node;
            this.lookup = lookup;
        }
    }

    private static final class Described {
        final Object node;
        final boolean required;

        Described(Object node, boolean required) {
            this.node = node;
            this.required = required;
        }
    }

    /** The node, in a view resolved, and what members derived from it, until the datafile changes. */
    private static final class Memo {
        final Object entry;
        final String revision;
        /** For a view, how many times the context or sticky values had changed, or null for a handle without one. */
        final Long contextVersion;
        final Described described;
        final Map<String, Object> made = new ConcurrentHashMap<>();

        Memo(Object entry, String revision, Long contextVersion, Described described) {
            this.entry = entry;
            this.revision = revision;
            this.contextVersion = contextVersion;
            this.described = described;
        }
    }

    private final Context context;
    private final String key;
    private final List<Paths.Step> steps;
    private final String path;
    private final HandleOptions options;
    private final View view;
    private final Map<String, SchemaHandle> handles = new ConcurrentHashMap<>();
    private volatile Memo memo;

    SchemaHandle(Context context, String key, HandleOptions options) {
        this(context, key, options, List.of(), null);
    }

    private SchemaHandle(Context context, String key, HandleOptions options, List<Paths.Step> steps, View view) {
        this.context = context;
        this.key = key;
        this.options = options;
        this.steps = Collections.unmodifiableList(new ArrayList<>(steps));
        this.view = view;
        this.path = Paths.formatSteps(steps);
    }

    /** The schema's key, such as {@code signUp}. */
    public String getKey() { return key; }

    /** The field's path in its schema, such as {@code address.city} or {@code items[].name}, or empty for the schema. */
    public String getPath() { return path; }

    /** Its own key in the object it sits in, such as {@code city}, or empty for the schema itself. */
    public String getName() {
        if (steps.isEmpty()) return "";
        return String.valueOf(steps.get(steps.size() - 1).part());
    }

    // Validation

    /** Validates a value: maps, lists and primitives, a Jackson {@code JsonNode}, or an object Jackson can convert. */
    public ValidationResult validate(Object value) {
        return validate(value, null);
    }

    /**
     * Validates a value with a context merged over the instance's. Checks in code
     * that answer later are waited for, so prefer {@link #validateAsync} for those
     * where blocking a thread matters.
     */
    public ValidationResult validate(Object value, Map<String, Object> context) {
        CompletableFuture<ValidationResult> result = validateAsync(value, context);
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

    public CompletableFuture<ValidationResult> validateAsync(Object value) {
        return validateAsync(value, null);
    }

    /**
     * Validates a value, completing when every check in code has answered. The
     * rules and checks that answer at once run on the calling thread. Cancelling the
     * future stops waiting for the checks, and does not reach the application's own work.
     */
    public CompletableFuture<ValidationResult> validateAsync(Object value, Map<String, Object> context) {
        Object input = Json.plain(value);
        // The rules answer in the schema's evaluation, and checks in code run after it.
        Answered answered = answered(context, input);
        Run run = answered.run;
        Located located = answered.located;
        List<Check> checks = located == null ? List.of() : checks();
        if (checks.isEmpty()) return CompletableFuture.completedFuture(new ValidationResult(value, run.issues));
        return runChecks(value, input, context, run, located, checks);
    }

    public boolean isValid(Object value) {
        return validate(value).isValid();
    }

    public boolean isValid(Object value, Map<String, Object> context) {
        return validate(value, context).isValid();
    }

    /** The value, or a {@link SchemaValidationException} with the issues found. */
    public Object parse(Object value) {
        return parse(value, null);
    }

    public Object parse(Object value, Map<String, Object> context) {
        ValidationResult result = validate(value, context);
        if (!result.isValid()) throw new SchemaValidationException(key, result.getIssues());
        return value;
    }

    /**
     * Runs the body with a run in a read of the schema, so modules see it and its
     * conditions read the context they leave, for what answers nothing on its own.
     */
    private <T> T evaluated(Map<String, Object> given, Function<Run, T> body) {
        return context.store.read(key, contextFor(given), scope -> body.apply(run(scope)));
    }

    /** The context a call evaluates with: a view's, with one given to the call merged over it. */
    private Map<String, Object> contextFor(Map<String, Object> given) {
        if (view == null || view.context == null) return given;
        Map<String, Object> merged = new LinkedHashMap<>(view.context);
        if (given != null) merged.putAll(given);
        return merged;
    }

    private Run run(Store.Scope scope) {
        MessageInfo info = new MessageInfo(() -> scope.context);
        return new Run(key, new Messages.Sources(options == null ? null : options.getMessages(),
            context.options.getMessages(), info), context.options.getTranslator(), scope);
    }

    /**
     * Validates a value against the schema's rules in the schema's evaluation, and leaves the run
     * with its issues and where the field sits.
     */
    private final class Answered implements Function<Store.Scope, PackageAnswer> {
        private final Object value;
        Run run;
        Located located;

        Answered(Object value) {
            this.value = value;
        }

        @Override
        public PackageAnswer apply(Store.Scope scope) {
            Resolver.Resolved root = context.store.resolve(key);
            run = run(scope);
            located = applyRules(value, run, root);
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
        if (answered.run == null) answered.run = run(new Store.Scope(merged != null ? merged : Map.of(), null));
        Run run = answered.run;
        if ("valid".equals(evaluation.getReason())) {
            run.issues.clear();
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
     * its path, its code and the mutation that set its rule, never a value or a message, since
     * either can carry what people typed. A missing schema has no hash. Every valid validation
     * of an entry shares one answer.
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
            issues.add(issue.getMutation() == null
                ? Map.of("path", issue.getPath(), "code", issue.getCode())
                : Map.of("path", issue.getPath(), "code", issue.getCode(), "mutation", issue.getMutation()));
        }
        return new PackageAnswer(root != null ? "invalid" : "schema_not_found",
            details(false, hash, Collections.unmodifiableList(issues)));
    }

    private static Map<String, Object> details(boolean valid, Object hash, List<Object> issues) {
        return hash == null ? Map.of("valid", valid, "issues", issues) : Map.of("valid", valid, "hash", hash, "issues", issues);
    }

    /**
     * Where this handle's field sits in its schema, or null when the datafile lacks
     * it. In a view, the fields around it read the view's values, with the value
     * being validated in the field's place.
     */
    private Located locate(Object value, Run run, Resolver.Resolved root) {
        Store store = context.store;
        if (root == null) return null;
        Store.Walk walk = view == null ? null : new Store.Walk(
            Views.place(view.values, steps.subList(view.from, steps.size()), value), view.from,
            Views.adjuster(store, run.match));
        Store.Location field = Store.locate(store, root.node, steps, List.of(), List.of(), walk);
        if (field == null) return null;
        return new Located(store.compile(field.node), field.node, new Messages.Lookup(field.mpath, field.scopes, null, null));
    }

    private Located applyRules(Object value, Run run, Resolver.Resolved root) {
        Located located = locate(value, run, root);
        if (located == null) {
            // A field the schema lacks is not a schema the datafile lacks.
            if (root == null) context.store.reportMissing(key);
            Position position = new Position(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), null);
            Engine.report(run, position, "schemaNotFound",
                steps.isEmpty() ? Engine.params("schema", key) : Engine.params("schema", key, "field", path));
        } else {
            located.validate.validate(value, run, new Position(new ArrayList<>(), located.lookup.mpath, located.lookup.scopes, null));
        }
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
        List<Check> checks = new ArrayList<>();
        if (options == null) return checks;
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
        // A field's handle carries the checks at or inside it. One that reads other
        // fields needs the whole input, which only a view from the schema's root holds.
        if ((!reads.isEmpty() && !inRootView()) || ownerSteps.size() < steps.size()) return;
        for (int index = 0; index < steps.size(); index++) {
            if (!reaches(ownerSteps.get(index), steps.get(index))) return;
        }
        checks.add(new Check(owner, kind, ownerSteps.subList(steps.size(), ownerSteps.size()), reads));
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

    private CompletableFuture<ValidationResult> runChecks(Object original, Object value, Map<String, Object> given,
            Run run, Located located, List<Check> checks) {
        Map<String, Object> contextValue = run.sources.info.getContext();
        List<SchemaIssue> ruleIssues = new ArrayList<>(run.issues);
        // In a view from the root, a field's checks see the whole input with the value in its place,
        // as they would validating the schema, and the issues of the fields they read hold them back.
        boolean whole = inRootView();
        Object input = whole ? Views.place(view.values, steps, value) : value;
        List<SchemaIssue> readIssues = whole ? rootRuleIssues(input, given) : ruleIssues;
        CheckInfo info = new CheckInfo(input, contextValue);
        // Each check's issues keep their place, whatever order answers arrive in.
        List<List<SchemaIssue>> slots = new ArrayList<>();
        List<CompletableFuture<?>> pending = new ArrayList<>();
        // Set once the validation is cancelled, since a check that fails then says nothing.
        AtomicBoolean stopped = new AtomicBoolean();

        for (Check check : checks) {
            List<Target> targets = new ArrayList<>();
            expand(value, check.steps, 0, new ArrayList<>(), targets);
            for (Target target : targets) {
                if (blocked(target, check, ruleIssues, readIssues)) continue;
                List<SchemaIssue> slot = new ArrayList<>();
                slots.add(slot);
                Object outcome;
                try {
                    outcome = check.kind == CheckKind.REFINE
                        ? ((Refinement) check.owner).run(target.value, info)
                        : ((OptionSource) check.owner).runLookup(target.value, info);
                } catch (RuntimeException failed) {
                    broke(check, failed, stopped);
                    reportCheck(run, located, slot, "refineError", check, target.path);
                    continue;
                }
                if (outcome instanceof CompletionStage) {
                    pending.add(((CompletionStage<?>) outcome).toCompletableFuture().handle((answer, error) -> {
                        if (error != null) {
                            broke(check, error, stopped);
                            reportCheck(run, located, slot, "refineError", check, target.path);
                        }
                        else if (!passes(check.kind, answer)) reportCheck(run, located, slot, failure(check.kind), check, target.path);
                        return null;
                    }));
                } else if (!passes(check.kind, outcome)) {
                    reportCheck(run, located, slot, failure(check.kind), check, target.path);
                }
            }
        }

        Supplier<ValidationResult> finish = () -> {
            List<SchemaIssue> issues = new ArrayList<>(ruleIssues);
            for (List<SchemaIssue> slot : slots) issues.addAll(slot);
            return new ValidationResult(original, issues);
        };
        // Checks that answered at once have nothing left to wait for.
        if (pending.isEmpty()) return CompletableFuture.completedFuture(finish.get());
        CompletableFuture<ValidationResult> result = CompletableFuture.allOf(pending.toArray(new CompletableFuture[0]))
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

    /** A check that threw or completed exceptionally says why once per datafile, unless cancelling made it. */
    private void broke(Check check, Throwable error, AtomicBoolean stopped) {
        if (stopped.get()) return;
        Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
        String owner = check.owner instanceof Refinement ? ((Refinement) check.owner).getKey() : ((OptionSource) check.owner).getKey();
        String at = check.owner instanceof Refinement ? ((Refinement) check.owner).getPath() : ((OptionSource) check.owner).getPath();
        context.store.checkFailed(key, owner, at, cause);
    }

    private static boolean blocked(Target target, Check check, List<SchemaIssue> ruleIssues, List<SchemaIssue> readIssues) {
        for (SchemaIssue issue : ruleIssues) if (Paths.isAtOrInside(issue.getPath(), target.path)) return true;
        for (List<Paths.Step> read : check.reads) {
            for (SchemaIssue issue : readIssues) if (Paths.matchesSteps(issue.getPath(), read)) return true;
        }
        return false;
    }

    /** A refinement passes with {@code true}, and a lookup when it finds a choice, which {@code enum} reports otherwise. */
    private static boolean passes(CheckKind kind, Object answer) {
        return kind == CheckKind.REFINE ? Boolean.TRUE.equals(answer) : found(answer);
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

    private void reportCheck(Run run, Located located, List<SchemaIssue> slot, String code, Check check, List<Object> at) {
        Resolver resolve = context.store;
        Store.Location field = Store.locate(resolve, located.node, Paths.stepsOf(at), located.lookup.mpath, located.lookup.scopes, null);
        Messages.Lookup lookup;
        if (field != null) {
            lookup = new Messages.Lookup(field.mpath, field.scopes, Engine.titleOf(field.node, resolve), null);
        } else {
            List<String> mpath = new ArrayList<>(located.lookup.mpath);
            for (Object part : at) mpath.add(String.valueOf(part));
            lookup = new Messages.Lookup(mpath, located.lookup.scopes, null, null);
        }
        String ownerKey = check.owner instanceof Refinement ? ((Refinement) check.owner).getKey() : ((OptionSource) check.owner).getKey();
        String ownerMessage = check.owner instanceof Refinement ? ((Refinement) check.owner).getMessage() : ((OptionSource) check.owner).getMessage();
        String own = code.equals("refineError") ? null : ownerMessage;
        Map<String, Object> params = check.kind == CheckKind.REFINE ? Engine.params("refine", ownerKey) : Engine.params("optionSource", ownerKey);
        // Answers can arrive on other threads, and the run's list is not theirs to share.
        synchronized (run) {
            int before = run.issues.size();
            Engine.report(run, new Position(at, lookup.mpath, lookup.scopes, lookup.title), code, params, own);
            Engine.translate(run, before);
            List<SchemaIssue> added = run.issues.subList(before, run.issues.size());
            slot.addAll(added);
            added.clear();
        }
    }

    // Fields

    /** The handle for a field at a path, such as {@code address.city}, {@code items[].name} or {@code labels.*}. */
    public SchemaHandle field(String path) {
        return handle(path, () -> Paths.parse(path));
    }

    /**
     * The handle for one of an object's fields by its key, the same handle
     * {@code at} gives when the key reads as itself, and its own for a key such as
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
        SchemaHandle field = handles.get(id);
        if (field == null) {
            List<Paths.Step> next = new ArrayList<>(steps);
            next.addAll(more.get());
            field = new SchemaHandle(context, key, options, next, view);
            SchemaHandle existing = handles.putIfAbsent(id, field);
            if (existing != null) field = existing;
        }
        return field;
    }

    /**
     * The same handle with an input, such as the values a form has so far: its
     * members describe the rules with every mutation whose conditions match that
     * input, and the context, applied at every depth.
     */
    public SchemaHandle withInput(Object input) {
        return withInput(input, null);
    }

    public SchemaHandle withInput(Object input, Map<String, Object> context) {
        return new SchemaHandle(this.context, key, options, steps, new View(Json.plain(input), context, steps.size()));
    }

    // What the rules describe

    /** The node this handle describes, in a view with the matching mutations applied at every depth. */
    private Described describe(View view) {
        Store store = context.store;
        Resolver.Resolved root = store.resolve(key);
        if (root == null) return null;
        if (view == null) {
            Store.Location field = Store.locate(store, root.node, steps, List.of(), List.of(), null);
            return field == null ? null : new Described(field.node, field.required);
        }
        // A view's mutations match in a read of the schema, with the view's context.
        return store.read(key, view.context, scope -> {
            BiFunction<Object, Object, Object> adjust = Views.adjuster(store, scope);
            Store.Location field = Store.locate(store, root.node, steps, List.of(), List.of(),
                new Store.Walk(view.values, view.from, adjust));
            if (field == null) return null;
            return new Described(Views.resolveTree(field.node, field.value, adjust, store, List.of()), field.required);
        });
    }

    /**
     * What a member derives from the node, kept until the datafile changes, since a field's can come from a
     * referenced schema. A view's is kept until the context or sticky values change too, since its mutations'
     * conditions read them.
     */
    @SuppressWarnings("unchecked")
    private <T> T derive(String kind, BiFunction<Object, Boolean, T> make, T otherwise) {
        Store store = context.store;
        Object entry = store.entry(key);
        if (entry == null) return otherwise;
        String revision = store.api.getRevision();
        Long contextVersion = view == null ? null : store.contextVersion();
        Memo current = memo;
        if (current == null || current.entry != entry || !java.util.Objects.equals(current.revision, revision)
                || !java.util.Objects.equals(current.contextVersion, contextVersion)) {
            current = new Memo(entry, revision, contextVersion, describe(view));
            memo = current;
        }
        Described described = current.described;
        Object made = current.made.get(kind);
        if (made == null) {
            made = make.apply(described == null ? null : described.node, described != null && described.required);
            if (made == null) made = NULL;
            current.made.putIfAbsent(kind, made);
        }
        return made == NULL ? null : (T) made;
    }

    private static final Object NULL = new Object();

    /** The fields, relative to this handle, that its mutations' and issues' conditions read. */
    public List<String> getReads() {
        return derive("reads", (node, required) -> {
            Described base = describe(null);
            return Collections.unmodifiableList(Views.readsOf(base == null ? null : base.node, context.store));
        }, List.of());
    }

    /** Its annotations, over those of a schema its field references. */
    public Map<String, Object> getAnnotations() {
        return derive("annotations", (node, required) -> Derived.annotations(node, context.store), Map.of());
    }

    /** The keys of an object's fields, in its {@code order}. */
    List<String> getFieldKeys() {
        return derive("fieldKeys", (node, required) -> Derived.fieldKeys(node, context.store), List.of());
    }

    /** An object's fields' handles, in its {@code order}, or none for any other value. */
    public List<SchemaHandle> getFields() {
        List<SchemaHandle> fields = new ArrayList<>();
        for (String field : getFieldKeys()) fields.add(child(field));
        return Collections.unmodifiableList(fields);
    }

    /** The HTML validation attributes its rules imply, with {@code required} from the object it sits in. */
    public FieldConstraints getConstraints() {
        return derive("constraints", (node, required) -> Derived.constraints(node, required, context.store), FieldConstraints.NONE);
    }

    /** An object's fields' constraints by dot path, such as {@code address.city}, or none for any other value. */
    public Map<String, FieldConstraints> getFieldConstraints() {
        return derive("fieldConstraints", (node, required) -> Derived.fieldConstraints(node, context.store), Map.of());
    }

    /** The choices the field allows, in the order its rules list them, empty when it lists none. */
    public List<SchemaOption> getOptions() {
        return derive("options", (node, required) -> Derived.options(node, context.store), List.of());
    }

    /** An object's fields' choices by dot path, for the fields that list some. */
    public Map<String, List<SchemaOption>> getFieldOptions() {
        return derive("fieldOptions", (node, required) -> Derived.fieldOptions(node, context.store), Map.of());
    }

    /** The schema's own choice for a value, or null. */
    public SchemaOption option(Object value) {
        Object plain = Json.plain(value);
        for (SchemaOption option : getOptions()) if (Json.same(option.getValue(), plain)) return option;
        return null;
    }

    /** What the rules say the field renders as, for choosing an input, or null for a {@code oneOf} of shapes. */
    public RenderAs getRenderAs() {
        return derive("renderAs", (node, required) -> Derived.renderAs(node, context.store), null);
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

    private CheckInfo sourceInfo(Map<String, Object> given) {
        return new CheckInfo(view == null ? null : view.values, evaluated(given, run -> run.sources.info.getContext()));
    }

    // Changes

    /** Calls back when the datafile changes this handle's schema, until unsubscribed. */
    public FeaturevisorUnsubscribe subscribe(Runnable listener) {
        Store store = context.store;
        Object[] version = { store.version(key) };
        return context.schemas.listen(() -> {
            Object next = store.version(key);
            if (java.util.Objects.equals(next, version[0])) return;
            version[0] = next;
            listener.run();
        });
    }

    @Override
    public String toString() {
        return "SchemaHandle{" + key + (path.isEmpty() ? "" : " at " + path) + "}";
    }
}

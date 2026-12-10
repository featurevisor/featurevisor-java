package com.featurevisor.sdk;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** Request local active chain and completed prerequisite getter values. */
final class EvaluationSession {
    static final class Cycle extends IllegalStateException {
        Cycle() { super("Circular dependency"); }
    }

    static final class RequirementFailure extends IllegalStateException {
        RequirementFailure(RuntimeException cause) { super(cause.getMessage(), cause); }
    }

    private static final Object UNSUPPORTED = new Object();
    /** No memo entry, told apart from an entry whose value is null. */
    private static final Object MISSING = new Object();
    private static final int MAX_SNAPSHOT_DEPTH = 64;
    private static final int MAX_SNAPSHOT_NODES = 4096;

    /**
     * Memoisation is optional; host graphs must not cause unbounded traversal. Every value counts
     * against the bound before it is walked, and a cycle ends at the depth bound, so no record of
     * the values on the way down is needed.
     */
    private static final class Traversal {
        private int remaining = MAX_SNAPSHOT_NODES;

        boolean visit(int depth) { return depth <= MAX_SNAPSHOT_DEPTH && remaining-- > 0; }
    }

    private static final class Frame {
        private final DependencyOf requested;
        private DependencyOf current;
        private Frame(DependencyOf identity) { requested = identity; current = identity; }
    }

    private static final class MemoKey {
        private final InstanceEvaluationDataProvider data;
        private final String snapshot;
        private final Map<String, Object> stickyFeatures;
        private final Map<String, Object> stickyVariables;
        MemoKey(InstanceEvaluationDataProvider data, String snapshot,
                Map<String, Object> stickyFeatures, Map<String, Object> stickyVariables) {
            this.data = data;
            this.snapshot = snapshot;
            this.stickyFeatures = stickyFeatures;
            this.stickyVariables = stickyVariables;
        }
        @Override public boolean equals(Object other) {
            if (!(other instanceof MemoKey)) return false;
            MemoKey value = (MemoKey) other;
            return data == value.data && stickyFeatures == value.stickyFeatures
                && stickyVariables == value.stickyVariables && snapshot.equals(value.snapshot);
        }
        @Override public int hashCode() {
            int hash = 31 * System.identityHashCode(data) + snapshot.hashCode();
            return 31 * (31 * hash + System.identityHashCode(stickyFeatures))
                + System.identityHashCode(stickyVariables);
        }
    }

    private DependencyOf rootRequested;
    private DependencyOf rootCurrent;
    private List<Frame> frames;
    private Map<MemoKey, Object> memo;
    private java.util.Set<String> segments;
    private EvaluateOptions rootOptions;
    private List<EvaluateOptions> callbackOptions;
    private boolean cycleDetected;
    private RequirementFailure requirementFailure;

    boolean beginRoot(DependencyOf identity) {
        if (rootRequested != null) return false;
        rootRequested = rootCurrent = identity;
        return true;
    }

    void endRoot() {
        if (rootOptions != null) rootOptions.clearRequestSource();
        if (callbackOptions != null) {
            for (EvaluateOptions options : callbackOptions) options.clearRequestSource();
        }
        rootOptions = null;
        callbackOptions = null;
        rootRequested = rootCurrent = null;
        frames = null;
        memo = null;
        segments = null;
        cycleDetected = false;
        requirementFailure = null;
    }

    void retainCallbackOptions(EvaluateOptions options) {
        if (rootOptions == null) rootOptions = options;
        else if (rootOptions != options) {
            if (callbackOptions == null) callbackOptions = new ArrayList<>();
            callbackOptions.add(options);
        }
    }

    DependencyOf current() { return frames == null ? rootCurrent : frames.get(frames.size() - 1).current; }

    void updateCurrent(DependencyOf identity) {
        if (frames == null) rootCurrent = identity;
        else frames.get(frames.size() - 1).current = identity;
    }

    private void prepareFrames() {
        if (frames != null) return;
        frames = new ArrayList<>();
        if (rootRequested != null) {
            Frame root = new Frame(rootRequested);
            root.current = rootCurrent;
            frames.add(root);
        }
    }

    boolean hasDependencyStorage() { return frames != null || memo != null || segments != null; }

    void recordRequirementFailure(RequirementFailure error) { requirementFailure = error; }

    void throwIfFatal() {
        if (cycleDetected) throw new Cycle();
        if (requirementFailure != null) throw requirementFailure;
    }

    /** Lets a package evaluation's next condition answer after one that failed, as each call fails alone. */
    void clearFatal() {
        cycleDetected = false;
        requirementFailure = null;
    }

    <T> T segment(String key, Supplier<T> evaluate) {
        prepareFrames();
        if (segments == null) segments = new java.util.HashSet<>();
        if (segments.contains(key) || segments.size() + frames.size() - 1 >= 256) {
            cycleDetected = true;
            throw new Cycle();
        }
        segments.add(key);
        try { return evaluate.get(); }
        finally { segments.remove(key); }
    }

    Object read(EvaluateOptions requested, Supplier<Object> evaluate) {
        prepareFrames();
        if (memo == null) memo = new HashMap<>();
        if (frames.size() + (segments == null ? 0 : segments.size()) > 256) { cycleDetected = true; throw new Cycle(); }
        boolean borrowed = "composition".equals(requested.getDependencyPurpose());
        DependencyOf identity = DependencyOf.from(requested);
        for (Frame frame : frames) {
            if (frame.requested.equals(identity) || frame.current.equals(identity)) {
                cycleDetected = true;
                throw new Cycle();
            }
        }
        DependencyOf parent = current();
        MemoKey key = key(requested, parent);
        Object kept = key == null ? MISSING : memo.getOrDefault(key, MISSING);
        if (kept != MISSING) {
            Object cached = borrowed ? kept : copy(kept);
            if (cached != UNSUPPORTED) return cached;
            memo.remove(key);
        }
        frames.add(new Frame(identity));
        try {
            Object result = evaluate.get();
            throwIfFatal();
            if (key != null) {
                Object safe = borrowed ? result : copy(result);
                if (safe != UNSUPPORTED && key.equals(key(requested, parent))) memo.put(key, safe);
            }
            return result;
        } finally {
            frames.remove(frames.size() - 1);
        }
    }

    /**
     * The memo's key for a dependency read: what is read and for whom, the context, the sticky
     * source's generation and the modules' revision, written as one text in which every value
     * ends itself, a string by its length, so nothing is escaped or written twice. Null when the
     * context holds what the memo does not key, or more than its bound of values.
     */
    private static MemoKey key(EvaluateOptions options, DependencyOf parent) {
        try {
            StringBuilder out = new StringBuilder(128);
            Traversal traversal = new Traversal();
            DependencyOf identity = DependencyOf.from(options);
            text(out, identity.getType());
            text(out, identity.getFeatureKey());
            text(out, identity.getVariableKey());
            text(out, options.getDependencyPurpose());
            text(out, parent == null ? null : parent.getType());
            text(out, parent == null ? null : parent.getFeatureKey());
            text(out, parent == null ? null : parent.getVariableKey());
            if (!encode(out, options.getContext(), traversal, 0)) return null;
            text(out, options.getSourceGeneration());
            // The modules by the revision of their membership, which every module added or
            // removed changes, read as one value with the modules themselves.
            out.append('r').append(options.getModulesManager() == null ? 0L : options.getModulesManager().getRevision()).append(';');
            // Sticky maps and nested values are read only inputs. Identity plus
            // the owner's generation detects replacements without walking them.
            return new MemoKey(options.getInstanceEvaluationDataProvider(), out.toString(),
                options.getStickyFeatures(), options.getStickyVariables());
        } catch (RuntimeException error) {
            // A host collection may reject traversal or change while being inspected.
            return null;
        }
    }

    /** Text, or null, by its length, so it needs no escaping. */
    private static void text(StringBuilder out, String value) {
        if (value == null) out.append('n');
        else out.append('s').append(value.length()).append(':').append(value);
    }

    private static boolean immutableNumber(Object value) {
        Class<?> type = value.getClass();
        // Every double and float, NaN, the infinities and -0 included, whose text tells each
        // apart, so a context holding one keeps its memo.
        return type == Double.class || type == Float.class || type == Byte.class || type == Short.class
            || type == Integer.class || type == Long.class || type == BigInteger.class || type == BigDecimal.class;
    }

    /**
     * Writes a value so it ends itself: a tag, then text by its length or a number ended by a
     * semicolon, or a list's or a map's values between brackets, a map's by its sorted keys.
     */
    private static boolean encode(StringBuilder out, Object value, Traversal traversal, int depth) {
        if (!traversal.visit(depth)) return false;
        if (value == null) { out.append('n'); return true; }
        if (value instanceof String) { text(out, (String) value); return true; }
        if (value instanceof Boolean) { out.append((Boolean) value ? 't' : 'f'); return true; }
        if (value instanceof Number) return number(out, value);
        if (value instanceof Date) {
            // Any Date, by its class and what it holds, a Timestamp's nanoseconds included.
            out.append('D').append(value.getClass().getName()).append(':').append(((Date) value).getTime());
            Integer nanos = nanosOf((Date) value);
            if (nanos != null) out.append('.').append(nanos);
            out.append(';');
            return true;
        }
        if (value instanceof Enum) {
            // An enum constant by its type and name, whatever its toString says.
            out.append('E').append(((Enum<?>) value).getDeclaringClass().getName()).append(':');
            text(out, ((Enum<?>) value).name());
            return true;
        }
        if (immutableValue(value)) {
            // The dates conditions compare, and other values that cannot change, by what they hold.
            out.append('V').append(value.getClass().getName()).append(':');
            text(out, value.toString());
            return true;
        }
        if (value instanceof List) {
            List<?> values = (List<?>) value;
            // Counted against the bound before any is walked.
            if (values.size() > traversal.remaining) return false;
            out.append('[');
            for (Object item : values) if (!encode(out, item, traversal, depth + 1)) return false;
            out.append(']');
            return true;
        }
        if (value instanceof Map) return map(out, (Map<?, ?>) value, traversal, depth);
        if (value.getClass().isArray()) {
            int length = Array.getLength(value);
            if (length > traversal.remaining) return false;
            // By its class too, since an int[] and an Integer[] are not alike to a module.
            out.append('<').append(value.getClass().getName()).append(':');
            for (int index = 0; index < length; index++) {
                if (!encode(out, Array.get(value, index), traversal, depth + 1)) return false;
            }
            out.append('>');
            return true;
        }
        return false;
    }

    /**
     * A number by its type and its value, which a double's and a float's text tells apart for
     * NaN, the infinities and -0, and a BigDecimal's for its scale. Null for a number that can
     * change, such as an AtomicLong, which the memo does not key.
     */
    private static boolean number(StringBuilder out, Object value) {
        Class<?> type = value.getClass();
        if (type == Integer.class) out.append("di").append(((Integer) value).intValue());
        else if (type == Long.class) out.append("dl").append(((Long) value).longValue());
        else if (type == Double.class) out.append("dd").append(((Double) value).doubleValue());
        else if (type == Float.class) out.append("df").append(((Float) value).floatValue());
        else if (type == Short.class) out.append("ds").append(((Short) value).intValue());
        else if (type == Byte.class) out.append("db").append(((Byte) value).intValue());
        else if (type == BigInteger.class) out.append("dI").append(value);
        else if (type == BigDecimal.class) out.append("dM").append(value);
        else return false;
        out.append(';');
        return true;
    }

    /** A map by its keys in order, each with its value, so two maps alike give one text. */
    private static boolean map(StringBuilder out, Map<?, ?> values, Traversal traversal, int depth) {
        int size = values.size();
        // A key and a value for each entry, counted against the bound before any is walked.
        if (size > traversal.remaining / 2) return false;
        out.append('{');
        if (size == 1) {
            Map.Entry<?, ?> entry = values.entrySet().iterator().next();
            if (!entry(out, entry, traversal, depth)) return false;
        } else if (size > 1) {
            Object[] entries = values.entrySet().toArray();
            for (Object entry : entries) if (!(((Map.Entry<?, ?>) entry).getKey() instanceof String)) return false;
            Arrays.sort(entries, BY_KEY);
            for (Object entry : entries) if (!entry(out, (Map.Entry<?, ?>) entry, traversal, depth)) return false;
        }
        out.append('}');
        return true;
    }

    private static final java.util.Comparator<Object> BY_KEY = (left, right) ->
        ((String) ((Map.Entry<?, ?>) left).getKey()).compareTo((String) ((Map.Entry<?, ?>) right).getKey());

    private static boolean entry(StringBuilder out, Map.Entry<?, ?> entry, Traversal traversal, int depth) {
        if (!(entry.getKey() instanceof String) || !traversal.visit(depth + 1)) return false;
        text(out, (String) entry.getKey());
        return encode(out, entry.getValue(), traversal, depth + 1);
    }

    private static Object copy(Object value) {
        // A variable read with no value is kept as itself, so the memo tells it from null.
        if (value == ConditionReader.ABSENT) return value;
        try {
            return copy(value, new Traversal(), 0);
        } catch (RuntimeException error) {
            return UNSUPPORTED;
        }
    }

    /**
     * A Date's nanoseconds where its instant has them, as a {@code java.sql.Timestamp}'s does,
     * read through {@link Date#toInstant()} so the SDK needs no {@code java.sql}. Null for one
     * that has no instant, as a {@code java.sql.Date} has none.
     */
    private static Integer nanosOf(Date value) {
        if (value.getClass() == Date.class) return null;
        try {
            return value.toInstant().getNano();
        } catch (UnsupportedOperationException noInstant) {
            return null;
        }
    }

    /**
     * Values a context can hold that never change once made, the {@code java.time} types,
     * UUIDs, characters and enum constants, which the memo keys by what they hold, so a context
     * with a date, such as an {@code Instant}, or an ordinary user ID or plan, keeps dependencies
     * memoised.
     */
    private static boolean immutableValue(Object value) {
        return value instanceof java.time.temporal.TemporalAccessor && value.getClass().getName().startsWith("java.time.")
            || value instanceof java.util.UUID || value instanceof Character || value instanceof Enum;
    }

    private static Object copy(Object value, Traversal traversal, int depth) {
        if (!traversal.visit(depth)) return UNSUPPORTED;
        if (value == null || value instanceof String || value instanceof Boolean || immutableValue(value)) return value;
        if (value instanceof Number) return immutableNumber(value) ? value : UNSUPPORTED;
        // A copy of its own class with what it holds, a Timestamp's nanoseconds included.
        if (value instanceof Date) return ((Date) value).clone();
        if (value instanceof List) {
            List<?> values = (List<?>) value;
            if (values.size() > traversal.remaining) return UNSUPPORTED;
            List<Object> result = new ArrayList<>(values.size());
            for (Object item : values) {
                Object copied = copy(item, traversal, depth + 1);
                if (copied == UNSUPPORTED) return UNSUPPORTED;
                result.add(copied);
            }
            return result;
        }
        if (!(value instanceof Map)) return UNSUPPORTED;
        Map<?, ?> values = (Map<?, ?>) value;
        if (values.size() > traversal.remaining / 2) return UNSUPPORTED;
        Map<String, Object> result = new HashMap<>();
        for (Map.Entry<?, ?> entry : values.entrySet()) {
            if (!(entry.getKey() instanceof String)) return UNSUPPORTED;
            if (!traversal.visit(depth + 1)) return UNSUPPORTED;
            Object copied = copy(entry.getValue(), traversal, depth + 1);
            if (copied == UNSUPPORTED) return UNSUPPORTED;
            result.put((String) entry.getKey(), copied);
        }
        return result;
    }
}

package com.featurevisor.schemas;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The fields to validate again when another changes, by what that one is read as. Nothing changes it once made. */
final class Dependents {
    final Map<String, Set<String>> index = new LinkedHashMap<>();
    /** Those of them whose rules change inside them too, where the others are only asked for or told of. */
    final Map<String, Set<String>> reaching = new LinkedHashMap<>();

    private Dependents() {}

    private void add(String read, String target, boolean reaches) {
        if (target.isEmpty() || target.equals(read)) return;
        put(index, read, target);
        if (reaches) put(reaching, read, target);
    }

    /** A field told of what is inside it is a dependent of itself, so a change inside finds it. */
    private void addSelf(String target) {
        if (!target.isEmpty()) put(index, target, target);
    }

    private boolean reaches(String read, String target) {
        Set<String> targets = reaching.get(read);
        return targets != null && targets.contains(target);
    }

    private static void put(Map<String, Set<String>> into, String read, String target) {
        into.computeIfAbsent(read, key -> new LinkedHashSet<>()).add(target);
    }

    /**
     * Which fields, relative to a node, to validate again when another changes: for each field the
     * conditions of a mutation or an issue entry read, at any depth and through references, the fields
     * that mutation changes and the field that entry reports at, whether its conditions match now or
     * not, as {@link Views#readsOf} writes paths. An entry's {@code params} read too, since its message
     * words what they read. An entry also waits while a field it reads, or its own, is malformed, so
     * what can change the rules there changes the entry's answer, and any rule reads an excluded field
     * as absent.
     */
    static Dependents dependentsOf(Object node, Resolver resolve) {
        Indexing indexing = new Indexing(resolve);
        indexing.visit(node, "", new ArrayList<>(), null);
        indexing.takeAwayWholes();
        indexing.ofOptionalObjects(node);
        indexing.askForRequired();
        indexing.waitForEntries();
        indexing.followDecisions();
        return indexing.found;
    }

    /** A path as {@link Views#readsOf} writes it, with {@code []} for every index. */
    static String canonicalRead(List<Paths.Step> steps) {
        List<Paths.Step> general = new ArrayList<>(steps);
        general.replaceAll(step -> step.kind == Paths.Kind.INDEX ? Paths.Step.ITEMS : step);
        return Paths.formatSteps(general);
    }

    /**
     * A dependent's path for a form library, by the row and the key of the field that changed where the
     * two share a list or an open object, so a row's dependents are that row's: {@code items[].price} for
     * {@code items.2.room} is {@code items.2.price}, and {@code labels.*.note} for {@code labels.nl.text}
     * is {@code labels.nl.note}. What they do not share keeps {@code []} and {@code *}. {@code read} is
     * what the change was found by, as {@link Views#readsOf} writes it.
     */
    static String placeDependent(String dependent, String read, List<Paths.Step> changed) {
        List<Paths.Step> readSteps = Paths.parse(read);
        List<Paths.Step> placed = new ArrayList<>(Paths.parse(dependent));
        for (int at = 0; at < placed.size() && at < changed.size() && at < readSteps.size(); at++) {
            if (!sameStep(placed.get(at), readSteps.get(at))) break;
            placed.set(at, changed.get(at));
        }
        return Paths.formatSteps(placed);
    }

    private static boolean sameStep(Paths.Step step, Paths.Step other) {
        return step.kind == other.kind && (step.kind != Paths.Kind.KEY || step.key.equals(other.key));
    }

    /** A node with the shapes of its {@code oneOf} as an operation that writes some leaves them. */
    private static Map<String, Object> reshapedBy(Map<String, Object> operation, Views.Written written, Resolver resolve) {
        Map<String, Object> node = Engine.followNode(written.before, resolve);
        List<Object> shapes = new ArrayList<>();
        Object before = Json.get(node, "oneOf");
        if (before instanceof List) {
            // The whole list, one shape in the place of another, or one beside the others.
            boolean set = "set".equals(operation.get("op"));
            Object replaced = written.rest.size() > 1 ? written.rest.get(1) : null;
            List<?> list = (List<?>) before;
            for (int at = 0; at < list.size(); at++) {
                boolean stays = !set || (written.rest.size() > 1 && !(replaced instanceof Number && ((Number) replaced).intValue() == at));
                if (stays) shapes.add(list.get(at));
            }
        }
        Object value = operation.get("value");
        if (value instanceof List) shapes.addAll((List<?>) value);
        else shapes.add(value);
        Map<String, Object> reshaped = new LinkedHashMap<>();
        if (node != null) reshaped.putAll(node);
        reshaped.put("oneOf", shapes);
        return reshaped;
    }

    /** The names a value lists, a string, strings, or the lists of a map, for a change to what is required. */
    private static void namesIn(Object value, List<String> into) {
        if (value instanceof String) {
            if (!into.contains(value)) into.add((String) value);
        } else if (value instanceof List) {
            for (Object item : (List<?>) value) namesIn(item, into);
        } else if (value instanceof Map) {
            for (Object item : ((Map<?, ?>) value).values()) namesIn(item, into);
        }
    }

    /** The keywords that list an object's fields, so a change to one changes those fields rather than the object. */
    private static final List<String> LISTS_FIELDS = Arrays.asList("required", "dependentRequired");

    /** Whether an operation writes into one of those lists, so the fields it names are asked for or not, and no more. */
    private static boolean listsFields(Views.Written written) {
        return !written.rest.isEmpty() && written.rest.get(0) instanceof String && LISTS_FIELDS.contains(written.rest.get(0));
    }

    private static boolean writes(Views.Written written, String keyword) {
        return !written.rest.isEmpty() && keyword.equals(written.rest.get(0));
    }

    /**
     * The fields, relative to a node, that one of its mutation's operations changes: the field it
     * writes into, or for a change to what that object requires, every field it names. One that sets
     * or removes a whole list changes every field the list can hold too, whether the node, another
     * mutation or a schema it reaches into put it there. A change to {@code messages} changes no rule.
     */
    private static List<String> changedFields(Map<String, Object> operation, Views.Written written, List<Views.Write> writes,
            Resolver resolve) {
        if (!listsFields(written)) return written.at.isEmpty() ? List.of() : List.of(written.at);
        String keyword = (String) written.rest.get(0);
        List<String> names = new ArrayList<>();
        namesIn(operation.get("value"), names);
        Object op = operation.get("op");
        if ("set".equals(op) || "remove".equals(op)) {
            namesIn(Json.get(written.before, keyword), names);
            for (Views.Write write : writes) {
                if (write.written.at.equals(written.at) && writes(write.written, keyword)) namesIn(write.operation.get("value"), names);
            }
            // A change to one use of a schema comes after the schema's own, so it undoes those too.
            for (Object[] past : written.past) {
                for (Views.Write write : Views.writesOf(Json.map(past[1]), resolve)) {
                    if (Paths.joinPaths((String) past[0], write.written.at).equals(written.at) && writes(write.written, keyword)) {
                        namesIn(write.operation.get("value"), names);
                    }
                }
            }
        }
        List<String> fields = new ArrayList<>();
        for (String name : names) fields.add(Paths.joinKey(written.at, name));
        return fields;
    }

    /** Whether a path as {@link Views#readsOf} writes it leads inside what another does. */
    private static boolean isInside(String path, String around) {
        if (path.length() <= around.length() || !path.startsWith(around)) return false;
        char next = path.charAt(around.length());
        return next == '.' || next == '[';
    }

    /** Whether a field's rules can take an object, so it can be there with nothing in it. */
    private static boolean canHoldObject(Object field, Resolver resolve) {
        Map<String, Object> target = Json.map(field);
        if (target != null && target.get("schema") instanceof String) target = Engine.referenceOf(target, resolve);
        return target != null && ("object".equals(target.get("type")) || target.get("properties") instanceof Map || target.get("oneOf") instanceof List);
    }

    /**
     * Collects the names of an object's own fields, its variants' too, and of those it requires, since an
     * open object can require a key it does not list.
     */
    private static void ownFields(Object current, Resolver resolve, Set<String> listed, Set<String> required, List<String> seen) {
        Map<String, Object> node = Json.map(current);
        if (node == null) return;
        if (node.get("schema") instanceof String) {
            String key = (String) node.get("schema");
            if (!seen.contains(key)) ownFields(Engine.referenceOf(node, resolve), resolve, listed, required, with(seen, key));
            return;
        }
        if (node.get("properties") instanceof Map) {
            for (Object name : ((Map<?, ?>) node.get("properties")).keySet()) listed.add((String) name);
        }
        if (node.get("required") instanceof List) for (Object name : (List<?>) node.get("required")) required.add(String.valueOf(name));
        if (node.get("oneOf") instanceof List) {
            for (Object branch : (List<?>) node.get("oneOf")) ownFields(branch, resolve, listed, required, seen);
        }
    }

    /** Collects the path of everything inside a node at a place, at every depth. */
    private static void pathsInside(Object current, String at, Resolver resolve, Set<String> found, List<String> seen) {
        Map<String, Object> node = Json.map(current);
        if (node == null) return;
        if (node.get("schema") instanceof String) {
            String key = (String) node.get("schema");
            if (!seen.contains(key)) pathsInside(Engine.referenceOf(node, resolve), at, resolve, found, with(seen, key));
            return;
        }
        Views.forEachChild(node, (child, name, many) -> {
            String path = Views.childPath(at, name, many);
            if (name != null || many != null) found.add(path);
            pathsInside(child, path, resolve, found, seen);
            return child;
        });
    }

    private static List<String> with(List<String> seen, String key) {
        List<String> deeper = new ArrayList<>(seen);
        deeper.add(key);
        return deeper;
    }

    /** What an issue entry reads, and the field it reports at. */
    private static final class Entry {
        final List<String> reads;
        final String target;

        Entry(List<String> reads, String target) {
            this.reads = reads;
            this.target = target;
        }
    }

    /** A field another excludes or asks for, by that other one. */
    private static final class Decides {
        final String by;
        final String field;
        final boolean excludes;

        Decides(String by, String field, boolean excludes) {
            this.by = by;
            this.field = field;
            this.excludes = excludes;
        }
    }

    /** What a mutation writes, by its place. */
    private static final class Part {
        final String at;
        final Object node;

        Part(String at, Object node) {
            this.at = at;
            this.node = node;
        }
    }

    /** A field a mutation writes whole, which the schema need not list, with the object it sits in. */
    private static final class Whole {
        final String at;
        final String owner;
        final boolean inBranch;

        Whole(String at, String owner, boolean inBranch) {
            this.at = at;
            this.owner = owner;
            this.inBranch = inBranch;
        }
    }

    /** What making the index of a node gathers on the way. */
    private static final class Indexing {
        final Resolver resolve;
        final Dependents found = new Dependents();
        final List<Entry> entries = new ArrayList<>();
        final List<Decides> decides = new ArrayList<>();
        /**
         * The places that hold an object, which is there once it is asked for, even with no value in it, and
         * the fields it then requires.
         */
        final Map<String, List<String>> objects = new HashMap<>();
        /**
         * The places whose {@code required} a mutation writes, and those it writes whole, which can change
         * what an object always requires.
         */
        final Set<String> rewritten = new HashSet<>();
        /** The fields mutations require in an object, by the object's place. */
        final Map<String, List<String>> brought = new HashMap<>();
        final List<Part> parts = new ArrayList<>();
        final List<Whole> wholes = new ArrayList<>();
        /** The field that tells an object's variants apart, by the object's place. */
        final Map<String, String> telling = new HashMap<>();
        /** The places of what mutations add, inside what they write too. */
        final Set<String> added = new LinkedHashSet<>();

        Indexing(Resolver resolve) {
            this.resolve = resolve;
        }

        /** Choosing another variant takes away the fields of the one before. */
        private void takesAway(String by, String field) {
            found.add(by, field, true);
            decides.add(new Decides(by, field, true));
        }

        private void choose(Map<String, Object> current, String at) {
            Variants.Found variants = Variants.variantsOf(current, resolve);
            // Items that repeat, and a value that fits no shape or several, are told at the list and the choice.
            if (Boolean.TRUE.equals(current.get("uniqueItems")) || (variants == null && Derived.nonNullBranch(current, resolve) == null)) {
                found.addSelf(at);
            }
            if (variants == null) return;
            String by = Paths.joinKey(at, variants.key);
            telling.put(at, by);
            for (Variants.Branch branch : variants.branches) {
                for (String name : Json.map(branch.node.get("properties")).keySet()) takesAway(by, Paths.joinKey(at, name));
            }
        }

        void visit(Object value, String at, List<String> seen, String owner) {
            Map<String, Object> current = Json.map(value);
            if (current == null) return;
            Views.Joiner join = path -> Paths.joinDots(at, path);
            if (owner != null) {
                for (String keyword : Keywords.readKeywords(current)) {
                    Keywords.inputsOfSource(current.get(keyword), path -> found.add(Paths.joinDots(owner, path), at, false));
                }
            }
            List<Views.Write> writes = Views.writesOf(current, resolve);
            for (Views.Write write : writes) visitWrite(write, writes, at, seen, owner);
            if (current.get("issues") instanceof List) {
                for (Object each : (List<?>) current.get("issues")) {
                    Map<String, Object> entry = Json.map(each);
                    if (entry == null) continue;
                    String target = entry.get("path") instanceof String ? join.of((String) entry.get("path")) : at;
                    List<String> reads = new ArrayList<>();
                    Engine.inputsOf(entry.get("conditions"), path -> reads.add(join.of(path)));
                    Map<String, Object> params = Json.map(entry.get("params"));
                    if (params != null) {
                        for (Object param : params.values()) Keywords.inputsOfSource(param, path -> reads.add(join.of(path)));
                    }
                    entries.add(new Entry(reads, target));
                }
            }
            choose(current, at);
            if (current.get("dependentRequired") instanceof Map) {
                for (Map.Entry<?, ?> trigger : ((Map<?, ?>) current.get("dependentRequired")).entrySet()) {
                    List<String> names = new ArrayList<>();
                    namesIn(trigger.getValue(), names);
                    String by = Paths.joinKey(at, (String) trigger.getKey());
                    for (String name : names) {
                        found.add(by, Paths.joinKey(at, name), false);
                        decides.add(new Decides(by, Paths.joinKey(at, name), false));
                    }
                }
            }
            String key = Json.string(current.get("schema"));
            if (key != null && !seen.contains(key)) visit(Engine.referenceOf(current, resolve), at, with(seen, key), owner);
            Views.forEachChild(current, (child, name, many) -> {
                visit(child, Views.childPath(at, name, many), seen, name != null || "*".equals(many) ? at : owner);
                return child;
            });
        }

        private void visitWrite(Views.Write write, List<Views.Write> writes, String at, List<String> seen, String owner) {
            Views.Written written = write.written;
            String place = Paths.joinPaths(at, written.at);
            boolean whole = written.rest.isEmpty();
            boolean requires = writes(written, "required");
            List<String> fields = changedFields(write.operation, written, writes, resolve);
            // A field written whole, or in another variant, is excluded, or not, as what is written says.
            boolean excludes = whole || writes(written, "oneOf")
                || Views.someNode(written.part, resolve, each -> each.containsKey("excluded"));
            if (whole || requires) rewritten.add(place);
            parts.add(new Part(place, written.part));
            if (whole && written.owner != null) wholes.add(new Whole(place, Paths.joinPaths(at, written.owner), written.inBranch));
            namesIn(Json.get(written.part, "required"), brought.computeIfAbsent(place, key -> new ArrayList<>()));
            boolean reaches = !listsFields(written);
            Engine.inputsOf(write.mutation.get("conditions"), path -> {
                String by = Paths.joinDots(at, path);
                for (String field : fields) {
                    String target = Paths.joinPaths(at, field);
                    found.add(by, target, reaches);
                    if (excludes || requires) decides.add(new Decides(by, target, excludes));
                }
            });
            // What it writes reads once the mutation matches, as what the node holds does.
            visit(written.part, place, seen, Views.ownerOf(at, written, owner));
            if (writes(written, "oneOf") && !"remove".equals(write.operation.get("op"))) {
                choose(reshapedBy(write.operation, written, resolve), place);
            }
        }

        /** A field written whole into a branch goes when another is chosen. */
        void takeAwayWholes() {
            for (Whole whole : wholes) {
                String by = whole.inBranch ? telling.get(whole.owner) : null;
                if (by != null) takesAway(by, whole.at);
            }
        }

        /**
         * An optional object left with no values once read is not there, so each field inside one decides
         * whether its own fields are asked for, at every depth, the fields mutations add too.
         */
        void ofOptionalObjects(Object node) {
            for (Whole whole : wholes) added.add(whole.at);
            for (Part part : parts) pathsInside(part.node, part.at, resolve, added, new ArrayList<>());
            optionals(node, "", new ArrayList<>());
            for (Part part : parts) {
                if (added.contains(part.at)) optional(part.node, part.at, false, new ArrayList<>());
                optionals(part.node, part.at, new ArrayList<>());
            }
        }

        /** One its parent always requires is there whatever its fields hold, so they decide nothing. */
        private void optional(Object child, String path, boolean always, List<String> seen) {
            if (!canHoldObject(child, resolve)) return;
            Set<String> listed = new LinkedHashSet<>();
            Set<String> required = new LinkedHashSet<>(brought.getOrDefault(path, List.of()));
            ownFields(child, resolve, listed, required, seen);
            // Two variants can each hold a group of one name.
            List<String> asked = objects.computeIfAbsent(path, key -> new ArrayList<>());
            for (String name : required) asked.add(Paths.joinKey(path, name));
            if (always) return;
            listed.addAll(required);
            List<String> fields = new ArrayList<>(listed.size());
            for (String name : listed) fields.add(Paths.joinKey(path, name));
            Set<String> reads = new LinkedHashSet<>();
            pathsInside(child, path, resolve, reads, seen);
            for (String field : added) if (isInside(field, path)) reads.add(field);
            for (String read : reads) for (String field : fields) found.add(read, field, false);
        }

        private void optionals(Object current, String at, List<String> seen) {
            Map<String, Object> node = Json.map(current);
            if (node == null) return;
            if (node.get("schema") instanceof String) {
                String key = (String) node.get("schema");
                if (!seen.contains(key)) optionals(Engine.referenceOf(node, resolve), at, with(seen, key));
                return;
            }
            Views.forEachChild(node, (child, name, many) -> {
                String path = Views.childPath(at, name, many);
                // Items, open values and branches are never left out for being empty, and a mutation can
                // change what the parent requires.
                boolean always = name == null || (node.get("required") instanceof List && ((List<?>) node.get("required")).contains(name)
                    && !rewritten.contains(at) && !Derived.takesNull(child, resolve, new Seen()));
                optional(child, path, always, seen);
                optionals(child, path, seen);
                return child;
            });
        }

        /** A field asked for that is an object asks for its own required fields too. */
        void askForRequired() {
            for (Decides each : decides) {
                if (each.excludes) continue;
                for (String required : objects.getOrDefault(each.field, List.of())) found.add(each.by, required, false);
            }
        }

        /** Entries judge no shape themselves, so one pass over what the rest can change is enough. */
        void waitForEntries() {
            List<Map.Entry<String, Set<String>>> shaped = new ArrayList<>(found.index.entrySet());
            for (Entry entry : entries) {
                for (String read : entry.reads) found.add(read, entry.target, false);
                found.addSelf(entry.target);
                List<String> waitsFor = new ArrayList<>(entry.reads);
                waitsFor.add(entry.target);
                for (Map.Entry<String, Set<String>> changed : shaped) {
                    if (changesAny(changed.getKey(), changed.getValue(), waitsFor)) found.add(changed.getKey(), entry.target, false);
                }
            }
        }

        /** Whether a change to a field changes one an entry waits for, or the rules around it. */
        private boolean changesAny(String changed, Set<String> fields, List<String> waitsFor) {
            for (String field : fields) {
                for (String each : waitsFor) {
                    if (field.equals(each) || isInside(field, each) || (isInside(each, field) && found.reaches(changed, field))) return true;
                }
            }
            return false;
        }

        /**
         * Rules read an excluded field as absent, which changes what holds it too, and an empty object as there
         * only once it is asked for. So what decides either decides what they answer too, through as many fields
         * as decide about one another in turn.
         */
        void followDecisions() {
            Set<String> known = new LinkedHashSet<>(found.index.keySet());
            for (Decides each : decides) known.add(each.by);
            // The reads whose decisions each field's lead to.
            Map<String, Set<String>> leads = new LinkedHashMap<>();
            for (Decides each : decides) {
                for (String read : known) {
                    boolean led = read.equals(each.field)
                        ? each.excludes || objects.containsKey(each.field)
                        : each.excludes && (isInside(read, each.field) || isInside(each.field, read));
                    if (led) put(leads, each.by, read);
                }
            }
            // What each field names before any of this is added, since a walk reaches every step itself.
            Map<String, List<String>> own = new HashMap<>();
            found.index.forEach((read, targets) -> own.put(read, new ArrayList<>(targets)));
            for (String by : leads.keySet()) {
                // Each read is followed once, the ones found on the way after those before them.
                List<String> reads = new ArrayList<>(List.of(by));
                Set<String> seen = new HashSet<>(reads);
                for (int at = 0; at < reads.size(); at++) {
                    for (String next : leads.getOrDefault(reads.get(at), Set.of())) if (seen.add(next)) reads.add(next);
                }
                for (String read : reads) {
                    for (String target : own.getOrDefault(read, List.of())) found.add(by, target, found.reaches(read, target));
                }
            }
        }
    }
}

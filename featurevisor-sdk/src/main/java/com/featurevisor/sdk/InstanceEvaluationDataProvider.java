package com.featurevisor.sdk;

import com.featurevisor.sdk.Allocation;
import com.featurevisor.sdk.Condition;
import com.featurevisor.sdk.DatafileContent;
import com.featurevisor.sdk.Feature;
import com.featurevisor.sdk.Force;
import com.featurevisor.sdk.Operator;
import com.featurevisor.sdk.Range;
import com.featurevisor.sdk.Segment;
import com.featurevisor.sdk.Traffic;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.ArrayList;
import java.util.regex.Pattern;
import java.util.concurrent.ConcurrentHashMap;

/**
 * InstanceEvaluationDataProvider for Featurevisor SDK
 * Handles reading and parsing datafile content
 */
class InstanceEvaluationDataProvider {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    /**
     * Options for creating a InstanceEvaluationDataProvider
     */
    public static class InstanceEvaluationDataProviderOptions {
        private DatafileContent datafile;
        private DiagnosticReporter diagnostics;

        public InstanceEvaluationDataProviderOptions() {}

        public InstanceEvaluationDataProviderOptions datafile(DatafileContent datafile) {
            this.datafile = datafile;
            return this;
        }

        public InstanceEvaluationDataProviderOptions diagnostics(DiagnosticReporter diagnostics) {
            this.diagnostics = diagnostics;
            return this;
        }

        // Getters
        public DatafileContent getDatafile() { return datafile; }
        public DiagnosticReporter getDiagnostics() { return diagnostics; }
    }

    /**
     * Result of force matching
     */
    public static class ForceResult {
        private Force force;
        private Integer forceIndex;

        public ForceResult() {}

        public ForceResult(Force force, Integer forceIndex) {
            this.force = force;
            this.forceIndex = forceIndex;
        }

        // Getters and setters
        public Force getForce() { return force; }
        public void setForce(Force force) { this.force = force; }
        public Integer getForceIndex() { return forceIndex; }
        public void setForceIndex(Integer forceIndex) { this.forceIndex = forceIndex; }
    }

    private String schemaVersion;
    private String revision;
    private String featurevisorVersion;
    private Map<String, Segment> segments;
    private Map<String, Feature> features;
    private Map<String, GlobalVariable> variables;
    /** Top level keys besides the SDK's own, such as a {@code schemas} section, kept as the datafile has them. */
    private Map<String, Object> others;
    private DiagnosticReporter diagnostics;
    private Dependencies.Index dependencyIndex;

    synchronized Dependencies.Index getDependencyIndex() {
        if (dependencyIndex == null) dependencyIndex = Dependencies.create(getDatafile());
        return dependencyIndex;
    }

    synchronized Dependencies.Index deriveDependencyIndex(InstanceEvaluationDataProvider previous) {
        if (dependencyIndex == null) dependencyIndex = Dependencies.update(
            previous.getDependencyIndex(), previous.getDatafile(), getDatafile());
        return dependencyIndex;
    }

    synchronized int getCachedDependencyIndexCount() { return dependencyIndex == null ? 0 : 1; }

    int getCachedParsedTextCount() { return parsedExpressionCache.size(); }

    // Cache for regex patterns to avoid creating new objects for the same regex
    private Map<String, Pattern> regexCache;
    private Map<String, Object> parsedExpressionCache;
    /**
     * A definition normalized once for this datafile, and shared with the next one by a partial
     * update that keeps it. The value is written once, under the lock, and read without it, so a
     * cached read takes no lock.
     */
    private static final class EntityCache<T> {
        private volatile T value;

        /** The normalized definition, or null before the first read. */
        T peek() {
            return value;
        }

        T get(java.util.function.Supplier<Normalize.Result<T>> normalize, InstanceEvaluationDataProvider owner) {
            T cached = value;
            if (cached != null) return cached;
            Normalize.Result<T> result;
            synchronized (this) {
                if (value != null) return value;
                result = normalize.get();
                value = result.value;
            }
            owner.reportErrors(result.errors);
            return result.value;
        }
    }
    private final Map<String, EntityCache<Feature>> normalizedFeatures = new ConcurrentHashMap<>();
    private final Map<String, EntityCache<Segment>> normalizedSegments = new ConcurrentHashMap<>();
    private final Map<String, EntityCache<GlobalVariable>> normalizedVariables = new ConcurrentHashMap<>();

    public InstanceEvaluationDataProvider(InstanceEvaluationDataProviderOptions options) {
        DatafileContent datafile = options.getDatafile();
        this.diagnostics = options.getDiagnostics();

        this.schemaVersion = datafile.getSchemaVersion();
        this.revision = datafile.getRevision();
        this.featurevisorVersion = datafile.getFeaturevisorVersion();
        this.segments = datafile.getSegments();
        this.features = datafile.getFeatures();
        this.variables = datafile.getVariables();
        this.others = datafile.getOthers();
        if (this.segments == null) {
            this.segments = new HashMap<>();
        }
        if (this.features == null) {
            this.features = new HashMap<>();
        }
        if (this.variables == null) { this.variables = new HashMap<>(); }
        features.keySet().forEach(key -> normalizedFeatures.put(key, new EntityCache<>()));
        segments.keySet().forEach(key -> normalizedSegments.put(key, new EntityCache<>()));
        variables.keySet().forEach(key -> normalizedVariables.put(key, new EntityCache<>()));
        this.regexCache = new ConcurrentHashMap<>();
        this.parsedExpressionCache = new ConcurrentHashMap<>();
    }

    public String getRevision() {
        return revision;
    }

    public String getSchemaVersion() {
        return schemaVersion;
    }

    /** The release of Featurevisor that built the datafile, when it says. */
    String getFeaturevisorVersion() {
        return featurevisorVersion;
    }

    /**
     * A package's conditions object, by identity, with the names of the readers it was matched
     * with. Made once per match, for the lookup and the store after a miss, with its hash worked
     * out once.
     */
    static final class PackageCheck {
        private final Object conditions;
        private final String readers;
        private final int hash;
        PackageCheck(Object conditions, String readers) {
            this.conditions = conditions;
            this.readers = readers;
            this.hash = 31 * System.identityHashCode(conditions) + readers.hashCode();
        }
        @Override public boolean equals(Object other) {
            return other instanceof PackageCheck && ((PackageCheck) other).conditions == conditions
                && ((PackageCheck) other).readers.equals(readers);
        }
        @Override public int hashCode() { return hash; }
    }

    /** How many conditions the package check cache holds before it starts over. */
    static final int PACKAGE_CHECKS_KEPT = 1000;

    /**
     * What each package's conditions hold that this SDK does not know, or "" for nothing, for this
     * datafile. A new datafile starts empty, so its conditions are checked and reported again.
     */
    private volatile Map<PackageCheck, String> packageChecks = new ConcurrentHashMap<>();

    /**
     * The names of a package's readers as one key, whatever order they were given in. A single
     * reader, as packages pass, costs nothing.
     */
    static String readerNames(Map<String, ?> readers) {
        if (readers == null || readers.isEmpty()) return "";
        if (readers.size() == 1) return readers.keySet().iterator().next();
        String[] names = readers.keySet().toArray(new String[0]);
        java.util.Arrays.sort(names);
        return String.join("\u0000", names);
    }

    /**
     * What an earlier check of a package's conditions with these readers found: "" for nothing,
     * the construct this SDK does not know, or null when they have not been checked.
     */
    String checkedPackageConditions(PackageCheck check) {
        return packageChecks.get(check);
    }

    /**
     * Keeps what checking a package's conditions found, null for nothing. Past
     * {@link #PACKAGE_CHECKS_KEPT} conditions, as a package that makes them up at run time
     * reaches, the cache starts over, which only costs checking them again, since what was
     * reported is kept apart. It starts over as a new map, since clearing a full one locks each
     * of its bins in turn.
     */
    void keepPackageCheck(PackageCheck check, String construct) {
        Map<PackageCheck, String> checks = packageChecks;
        if (checks.size() >= PACKAGE_CHECKS_KEPT) packageChecks = checks = new ConcurrentHashMap<>(PACKAGE_CHECKS_KEPT);
        checks.put(check, construct == null ? "" : construct);
    }

    int getCachedPackageCheckCount() { return packageChecks.size(); }

    /** How many reports the package report set holds before it starts over. */
    static final int PACKAGE_REPORTS_KEPT = 1000;

    /**
     * What package entries have reported, by type, key, reader names and construct, for this
     * datafile. The conditions themselves are never kept, so text a package builds at run time
     * cannot grow it with every call, and entries a package names at run time cannot grow it
     * past {@link #PACKAGE_REPORTS_KEPT}.
     */
    private final java.util.Set<List<String>> packageReports = ConcurrentHashMap.newKeySet();

    int getCachedPackageReportCount() { return packageReports.size(); }

    /**
     * Modules whose {@code observeEvaluation} threw during this datafile's revision, so each is
     * reported once per revision. A new datafile starts with none. Past
     * {@link #PACKAGE_REPORTS_KEPT} it starts over, so modules added and removed at run time
     * cannot grow it.
     */
    private final java.util.Set<FeaturevisorModule> failedObservers = ConcurrentHashMap.newKeySet();

    /** Whether a module's observer failed for the first time in this revision, and is to be reported. */
    boolean firstObserverFailure(FeaturevisorModule module) {
        if (failedObservers.contains(module)) return false;
        if (failedObservers.size() >= PACKAGE_REPORTS_KEPT) failedObservers.clear();
        return failedObservers.add(module);
    }

    /**
     * Whether a package's entry reports a construct this SDK does not know now: the first time
     * for each entry, set of readers and construct, so two entries with the same conditions both
     * say they are affected, and one entry says each construct once. Past
     * {@link #PACKAGE_REPORTS_KEPT} reports the set starts over, as JavaScript's caches do, so a
     * construct never reported before still reports, and one reported before reports again at
     * most once each time the set starts over, never on every call.
     */
    boolean firstPackageReport(String type, String key, String readers, String construct) {
        List<String> report = java.util.Arrays.asList(type, key, readers, construct);
        if (packageReports.contains(report)) return false;
        if (packageReports.size() >= PACKAGE_REPORTS_KEPT) packageReports.clear();
        return packageReports.add(report);
    }

    public DatafileContent getDatafile() {
        DatafileContent datafile = new DatafileContent();
        datafile.setSchemaVersion(this.schemaVersion);
        datafile.setRevision(this.revision);
        datafile.setFeaturevisorVersion(this.featurevisorVersion);
        datafile.setSegments(this.segments);
        datafile.setFeatures(this.features);
        datafile.setVariables(this.variables);
        datafile.replaceOthers(this.others);
        return datafile;
    }

    /** A section of the datafile by name, such as {@code schemas}, or null when it has none. */
    Map<String, Object> getSection(String name) {
        return DatafileContent.asSection(others.get(name));
    }

    public Segment getSegment(String segmentKey) {
        Segment segment = segments.get(segmentKey);

        if (segment == null) {
            return null;
        }

        // A cached read builds no normalizing callback.
        EntityCache<Segment> cache = normalizedSegments.get(segmentKey);
        Segment cached = cache.peek();
        return cached != null ? cached
            : cache.get(() -> Normalize.segment(segmentKey, segment, false, featurevisorVersion), this);
    }

    public List<String> getFeatureKeys() {
        return new ArrayList<>(features.keySet());
    }

    public Feature getFeature(String featureKey) {
        Feature source = features.get(featureKey);
        if (source == null) return null;
        EntityCache<Feature> cache = normalizedFeatures.get(featureKey);
        Feature cached = cache.peek();
        return cached != null ? cached
            : cache.get(() -> Normalize.feature(featureKey, source, false, featurevisorVersion), this);
    }

    public List<String> getGlobalVariableKeys() { return new ArrayList<>(variables.keySet()); }
    public GlobalVariable getGlobalVariable(String key) {
        GlobalVariable source = variables.get(key);
        if (source == null) return null;
        EntityCache<GlobalVariable> cache = normalizedVariables.get(key);
        GlobalVariable cached = cache.peek();
        return cached != null ? cached
            : cache.get(() -> Normalize.variable(key, source, false, featurevisorVersion), this);
    }

    /** Reports what normalizing definitions found: conditions that fail to parse, and those with a construct this SDK does not know. */
    void reportErrors(List<Map<String, Object>> errors) {
        for (Map<String, Object> error : errors) {
            Map<String, Object> details = new LinkedHashMap<>(error);
            if (Supported.CODE.equals(details.get("code"))) {
                diagnostics.warn(Supported.message(details.get("construct")), details);
            } else {
                details.put("code", "conditions_parse_error");
                diagnostics.error("Error parsing conditions", details);
            }
        }
    }

    void retainCaches(InstanceEvaluationDataProvider previous, DatafileContent incoming) {
        previous.normalizedFeatures.forEach((key, value) -> {
            if (!incoming.getFeatures().containsKey(key) && features.get(key) == previous.features.get(key)) normalizedFeatures.put(key, value);
        });
        previous.normalizedSegments.forEach((key, value) -> {
            if (!incoming.getSegments().containsKey(key) && segments.get(key) == previous.segments.get(key)) normalizedSegments.put(key, value);
        });
        previous.normalizedVariables.forEach((key, value) -> {
            if ((incoming.getVariables() == null || !incoming.getVariables().containsKey(key)) && variables.get(key) == previous.variables.get(key)) normalizedVariables.put(key, value);
        });
    }

    public List<String> getVariableKeys(String featureKey) {
        Feature feature = getFeature(featureKey);

        if (feature == null || feature.getVariablesSchema() == null) {
            return new ArrayList<>();
        }

        return new ArrayList<>(feature.getVariablesSchema().keySet());
    }

    public boolean hasVariations(String featureKey) {
        Feature feature = getFeature(featureKey);

        if (feature == null) {
            return false;
        }

        return feature.getVariations() != null && !feature.getVariations().isEmpty();
    }

    /**
     * {@link #getRegex} as the comparisons take it, made once for the datafile rather than as a
     * new lambda for every comparison.
     */
    private final Conditions.GetRegex regexes = this::getRegex;

    Conditions.GetRegex regexes() { return regexes; }

    public Pattern getRegex(String regexString, String regexFlags) {
        String flags = regexFlags != null ? regexFlags : "";
        String cacheKey = regexString + "-" + flags;

        if (regexCache.containsKey(cacheKey)) {
            return regexCache.get(cacheKey);
        }

        try {
            Pattern regex = Pattern.compile(Conditions.normalizePortableRegex(regexString, flags), getPatternFlags(flags));
            regexCache.put(cacheKey, regex);
            return regex;
        } catch (IllegalArgumentException e) {
            throw e;
        }
    }

    private int getPatternFlags(String flags) {
        int patternFlags = 0;
        if (flags.contains("i")) patternFlags |= Pattern.CASE_INSENSITIVE;
        if (flags.contains("m")) patternFlags |= Pattern.MULTILINE;
        if (flags.contains("s")) patternFlags |= Pattern.DOTALL;
        if (flags.contains("u")) patternFlags |= Pattern.UNICODE_CASE;
        for (char flag : flags.toCharArray()) {
            if ("gimsuy".indexOf(flag) == -1) {
                throw new IllegalArgumentException("Invalid regular expression flag: " + flag);
            }
        }
        return patternFlags;
    }

    public boolean allConditionsAreMatched(Object conditions, Map<String, Object> context) {
        if (conditions instanceof String) {
            String conditionsStr = (String) conditions;
            if ("*".equals(conditionsStr)) {
                return true;
            }
            return false;
        }

        Conditions.GetRegex getRegex = regexes;

        // Handle Condition object
        if (conditions instanceof Condition) {
            Condition condition = (Condition) conditions;
            try {
                return Conditions.conditionIsMatched(condition, context, getRegex);
            } catch (Exception e) {
                Map<String, Object> details = new HashMap<>();
                details.put("code", "condition_match_error");
                details.put("originalError", e);
                details.put("condition", condition);
                details.put("context", context);
                diagnostics.warn(e.getMessage(), details);
                return false;
            }
        }

        // Handle Map (plain condition object)
        if (conditions instanceof Map) {
            Map<String, Object> conditionMap = (Map<String, Object>) conditions;

            // Check if it's a plain condition with attribute
            if (conditionMap.containsKey("attribute")) {
                try {
                    // Convert Map to Condition object
                    Condition condition = new Condition();
                    condition.setAttribute((String) conditionMap.get("attribute"));

                    // An operator that is not text names no comparison, so it does not match,
                    // as one this SDK does not know or none at all.
                    Object operatorValue = conditionMap.get("operator");
                    if (operatorValue != null && !(operatorValue instanceof String)) return false;
                    if (operatorValue != null) {
                        condition.setOperator(Operator.lookup((String) operatorValue));
                    }

                    condition.setValue(conditionMap.get("value"));
                    condition.setRegexFlags((String) conditionMap.get("regexFlags"));
                    Object from = conditionMap.get("valueFrom");
                    if (from != null) {
                        // A valueFrom that is not an object reads nothing, so it never matches.
                        if (!(from instanceof Map)) return false;
                        condition.setValueFrom((Map<String, Object>) from);
                    }

                    return Conditions.conditionIsMatched(condition, context, getRegex);
                } catch (Exception e) {
                    Map<String, Object> details = new HashMap<>();
                    details.put("code", "condition_match_error");
                    details.put("originalError", e);
                    details.put("condition", copyDiagnosticCondition(conditionMap));
                    details.put("context", context);
                    diagnostics.warn(e.getMessage(), details);
                    return false;
                }
            }
        }

        // Handle Map (complex conditions)
        if (conditions instanceof Map) {
            Map<String, Object> conditionsMap = (Map<String, Object>) conditions;

            // Handle AND conditions
            if (conditionsMap.containsKey("and") && conditionsMap.get("and") instanceof List) {
                List<Object> andConditions = (List<Object>) conditionsMap.get("and");
                return andConditions.stream().allMatch(c -> allConditionsAreMatched(c, context));
            }

            // Handle OR conditions
            if (conditionsMap.containsKey("or") && conditionsMap.get("or") instanceof List) {
                List<Object> orConditions = (List<Object>) conditionsMap.get("or");
                return orConditions.stream().anyMatch(c -> allConditionsAreMatched(c, context));
            }

            // Handle NOT conditions
            if (conditionsMap.containsKey("not") && conditionsMap.get("not") instanceof List) {
                List<Object> notConditions = (List<Object>) conditionsMap.get("not");
                Map<String, Object> andCondition = new HashMap<>();
                andCondition.put("and", notConditions);
                return !allConditionsAreMatched(andCondition, context);
            }
        }

        // Handle List of conditions
        if (conditions instanceof List) {
            List<Object> conditionsList = (List<Object>) conditions;

            // If the list contains only one item and it's a Map with and/or/not, treat it as a single complex condition
            if (conditionsList.size() == 1 && conditionsList.get(0) instanceof Map) {
                Map<String, Object> singleCondition = (Map<String, Object>) conditionsList.get(0);
                if (singleCondition.containsKey("and") || singleCondition.containsKey("or") || singleCondition.containsKey("not")) {
                    return allConditionsAreMatched(singleCondition, context);
                }
            }

            // Otherwise, treat as a list of conditions (all must be true)
            return conditionsList.stream().allMatch(c -> allConditionsAreMatched(c, context));
        }

        return false;
    }

    private static Object copyDiagnosticCondition(Object value) {
        // Diagnostic callbacks must not mutate cached expression trees.
        if (value instanceof Map) {
            Map<Object, Object> copy = new LinkedHashMap<>();
            ((Map<?, ?>) value).forEach((key, item) -> copy.put(key, copyDiagnosticCondition(item)));
            return copy;
        }
        if (value instanceof List) {
            List<Object> copy = new ArrayList<>(((List<?>) value).size());
            for (Object item : (List<?>) value) {
                copy.add(copyDiagnosticCondition(item));
            }
            return copy;
        }
        return value;
    }

    public boolean segmentIsMatched(Segment segment, Map<String, Object> context) {
        return allConditionsAreMatched(segment.getConditions(), context);
    }

    public boolean allSegmentsAreMatched(Object groupSegments, Map<String, Object> context) {
        if ("*".equals(groupSegments)) {
            return true;
        }

        if (groupSegments instanceof String) {
            String segmentKey = (String) groupSegments;
            Segment segment = getSegment(segmentKey);

            if (segment != null) {
                return segmentIsMatched(segment, context);
            }

            return false;
        }

        if (groupSegments instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> groupSegmentsMap = (Map<String, Object>) groupSegments;

            if (groupSegmentsMap.containsKey("and") && groupSegmentsMap.get("and") instanceof List) {
                @SuppressWarnings("unchecked")
                List<Object> andSegments = (List<Object>) groupSegmentsMap.get("and");
                return andSegments.stream().allMatch(s -> allSegmentsAreMatched(s, context));
            }

            if (groupSegmentsMap.containsKey("or") && groupSegmentsMap.get("or") instanceof List) {
                @SuppressWarnings("unchecked")
                List<Object> orSegments = (List<Object>) groupSegmentsMap.get("or");
                return orSegments.stream().anyMatch(s -> allSegmentsAreMatched(s, context));
            }

            if (groupSegmentsMap.containsKey("not") && groupSegmentsMap.get("not") instanceof List) {
                @SuppressWarnings("unchecked")
                List<Object> notSegments = (List<Object>) groupSegmentsMap.get("not");
                return !notSegments.stream().allMatch(s -> allSegmentsAreMatched(s, context));
            }
        }

        if (groupSegments instanceof List) {
            @SuppressWarnings("unchecked")
            List<Object> groupSegmentsList = (List<Object>) groupSegments;
            return groupSegmentsList.stream().allMatch(s -> allSegmentsAreMatched(s, context));
        }

        return false;
    }

    public Traffic getMatchedTraffic(List<Traffic> traffic, Map<String, Object> context) {


        return traffic.stream()
            .filter(t -> allSegmentsAreMatched(parseSegmentsIfStringified(t.getSegments()), context))
            .findFirst()
            .orElse(null);
    }

    public Traffic getMatchedTraffic(List<Traffic> traffic, EvaluateOptions options) {
        if (traffic != null) for (Traffic entry : traffic) {
            if (Evaluate.conditionsAreMatched(entry.getConditions(), options)) return entry;
        }
        return null;
    }

    public ForceResult getMatchedForce(Feature feature, EvaluateOptions options) {
        if (feature.getForce() != null) for (int index = 0; index < feature.getForce().size(); index++) {
            Force force = feature.getForce().get(index);
            if (Evaluate.conditionsAreMatched(force.getConditions(), options)) return new ForceResult(force, index);
        }
        return new ForceResult();
    }

    public Allocation getMatchedAllocation(Traffic traffic, int bucketValue) {
        if (traffic.getAllocation() == null) {
            return null;
        }

        for (Allocation allocation : traffic.getAllocation()) {
            Range range = allocation.getRange();
            if (range != null && range.getRange() != null && range.getRange().size() >= 2) {
                int start = range.getRange().get(0);
                int end = range.getRange().get(1);

                if (start <= bucketValue && end >= bucketValue) {
                    return allocation;
                }
            }
        }

        return null;
    }

    public ForceResult getMatchedForce(Object featureKey, Map<String, Object> context) {
        ForceResult result = new ForceResult();

        Feature feature;
        if (featureKey instanceof String) {
            feature = getFeature((String) featureKey);
        } else if (featureKey instanceof Feature) {
            feature = (Feature) featureKey;
        } else {
            return result;
        }

        if (feature == null || feature.getForce() == null) {
            return result;
        }

        for (int i = 0; i < feature.getForce().size(); i++) {
            Force currentForce = feature.getForce().get(i);

            if (currentForce.getConditions() != null &&
                allConditionsAreMatched(parseConditionsIfStringified(currentForce.getConditions()), context)) {
                result.setForce(currentForce);
                result.setForceIndex(i);
                break;
            }

            if (currentForce.getSegments() != null &&
                allSegmentsAreMatched(parseSegmentsIfStringified(currentForce.getSegments()), context)) {
                result.setForce(currentForce);
                result.setForceIndex(i);
                break;
            }
        }

        return result;
    }

    public Object parseConditionsIfStringified(Object conditions) {
        if (!(conditions instanceof String)) {
            // already parsed
            return conditions;
        }

        String conditionsStr = (String) conditions;
        if ("*".equals(conditionsStr)) {
            // everyone
            return conditions;
        }

        Object cached = parsedExpressionCache.get(conditionsStr);
        if (cached != null) {
            return cached;
        }

        Object parsed = parseConditionsUncached(conditionsStr);
        return parsed != null && parsed != conditions ? keepParsed(conditionsStr, parsed) : parsed;
    }

    /** How many texts the parse cache holds before it starts over, as JavaScript's does. */
    static final int PARSED_TEXTS_KEPT = 1000;

    /**
     * Keeps a parse of conditions or segments text. Past {@link #PARSED_TEXTS_KEPT} texts, as a
     * package building conditions at run time reaches, the cache starts over, so it cannot grow
     * without bound.
     */
    private Object keepParsed(String text, Object parsed) {
        if (parsedExpressionCache.size() >= PARSED_TEXTS_KEPT) parsedExpressionCache.clear();
        Object existing = parsedExpressionCache.putIfAbsent(text, parsed);
        return existing != null ? existing : parsed;
    }

    private Object parseConditionsUncached(String conditions) {
        try {
            return OBJECT_MAPPER.readValue(conditions, Object.class);
        } catch (Exception e) {
            Map<String, Object> details = new HashMap<>();
            details.put("code", "conditions_parse_error");
            details.put("originalError", e);
            details.put("conditions", conditions);
            diagnostics.error("Error parsing conditions", details);
            return conditions;
        }
    }

    public Object parseSegmentsIfStringified(Object segments) {
        if (segments instanceof String) {
            String segmentsStr = (String) segments;
            if (segmentsStr.startsWith("{") || segmentsStr.startsWith("[")) {
                Object cached = parsedExpressionCache.get(segmentsStr);
                if (cached != null) {
                    return cached;
                }
                try {
                    Object parsed = OBJECT_MAPPER.readValue(segmentsStr, Object.class);
                    if (parsed == null) {
                        return null;
                    }
                    return keepParsed(segmentsStr, parsed);
                } catch (Exception e) {
                    throw new IllegalArgumentException("Error parsing segments", e);
                }
            }
        }

        return segments;
    }

    synchronized void clearCaches() {
        dependencyIndex = null;
        regexCache.clear();
        parsedExpressionCache.clear();
    }
}

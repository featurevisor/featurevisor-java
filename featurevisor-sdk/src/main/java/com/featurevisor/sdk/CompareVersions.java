package com.featurevisor.sdk;

import java.util.regex.Pattern;
import java.util.regex.Matcher;
import java.util.List;
import java.util.ArrayList;

/**
 * Utility class for comparing semantic versions
 * Based on the TypeScript implementation from: https://github.com/omichelsen/compare-versions
 */
public final class CompareVersions {

    private CompareVersions() {}

    private static final Pattern SEMVER_PATTERN = Pattern.compile(
        "^[v^~<>=]*?(\\d+)(?:\\.([x*]|\\d+)(?:\\.([x*]|\\d+)(?:\\.([x*]|\\d+))?(?:-([\\da-z\\-]+(?:\\.[\\da-z\\-]+)*))?(?:\\+[\\da-z\\-]+(?:\\.[\\da-z\\-]+)*)?)?)?$",
        Pattern.CASE_INSENSITIVE
    );

    /** Whether the version operators can compare a value, as a schema's {@code format: semver} asks. */
    public static boolean isValidVersion(Object version) {
        if (!(version instanceof String)) return false;
        try {
            compareVersions((String) version, (String) version);
            return true;
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    /**
     * Compare two semantic version strings
     * @param v1 First version string
     * @param v2 Second version string
     * @return -1 if v1 is less than v2, 0 if equal, 1 if v1 is greater than v2
     */
    public static int compareVersions(String v1, String v2) {
        // validate input and split into segments
        List<String> n1 = validateAndParse(v1);
        List<String> n2 = validateAndParse(v2);

        // Separate the prerelease from the core components
        String p1 = n1.size() > 0 ? n1.remove(n1.size() - 1) : null;
        String p2 = n2.size() > 0 ? n2.remove(n2.size() - 1) : null;

        // validate numbers
        int r = compareSegments(n1, n2, false);
        if (r != 0) return r;

        // validate pre-release
        if (p1 != null && p2 != null) {
            return compareSegments(splitByDot(p1), splitByDot(p2), true);
        } else if (p1 != null || p2 != null) {
            return p1 != null ? -1 : 1;
        }

        return 0;
    }

    private static List<String> validateAndParse(String version) {
        if (version == null) {
            throw new TypeError("Invalid argument expected string");
        }

        Matcher match = SEMVER_PATTERN.matcher(version);
        if (!match.matches()) {
            throw new Error("Invalid argument not valid semver ('" + version + "' received)");
        }

        List<String> result = new ArrayList<>();
        for (int i = 1; i <= match.groupCount(); i++) {
            result.add(match.group(i));
        }
        return result;
    }

    private static boolean isWildcard(String s) {
        return "*".equals(s) || "x".equals(s) || "X".equals(s);
    }

    private static boolean isNumeric(String value) {
        if (value.isEmpty()) return false;
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            if (character < '0' || character > '9') return false;
        }
        return true;
    }

    private static int significantStart(String value) {
        int start = 0;
        while (start < value.length() && value.charAt(start) == '0') start++;
        return start;
    }

    private static int compareStrings(String a, String b, boolean prerelease) {
        if (!prerelease && (isWildcard(a) || isWildcard(b))) return 0;
        boolean an = isNumeric(a), bn = isNumeric(b);
        if (an && bn) {
            int aStart = significantStart(a), bStart = significantStart(b);
            int aLength = a.length() - aStart, bLength = b.length() - bStart;
            if (aLength != bLength) return Integer.compare(aLength, bLength);
            for (int i = 0; i < aLength; i++) {
                int result = Character.compare(a.charAt(aStart + i), b.charAt(bStart + i));
                if (result != 0) return Integer.signum(result);
            }
            return 0;
        } else if (prerelease && an != bn) {
            return an ? -1 : 1;
        }
        return Integer.signum(a.compareTo(b));
    }

    private static int compareSegments(List<String> a, List<String> b, boolean prerelease) {
        int maxLength = Math.max(a.size(), b.size());

        for (int i = 0; i < maxLength; i++) {
            if (prerelease && (i == a.size() || i == b.size())) return Integer.compare(a.size(), b.size());
            String aVal = i < a.size() && a.get(i) != null ? a.get(i) : "0";
            String bVal = i < b.size() && b.get(i) != null ? b.get(i) : "0";

            int r = compareStrings(aVal, bVal, prerelease);
            if (r != 0) return r;
        }

        return 0;
    }

    private static List<String> splitByDot(String str) {
        List<String> result = new ArrayList<>();
        if (str != null) {
            String[] parts = str.split("\\.");
            for (String part : parts) {
                result.add(part);
            }
        }
        return result;
    }

    // Custom exception classes to match TypeScript behavior
    public static class TypeError extends RuntimeException {
        public TypeError(String message) {
            super(message);
        }
    }

    public static class Error extends RuntimeException {
        public Error(String message) {
            super(message);
        }
    }
}

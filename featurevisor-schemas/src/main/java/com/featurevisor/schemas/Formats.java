package com.featurevisor.schemas;

import com.featurevisor.sdk.CompareVersions;
import com.featurevisor.sdk.Conditions;
import java.util.Arrays;
import java.util.List;

/**
 * What each {@code format} accepts, the text Featurevisor's own operators compare. Any other shape
 * of text is a project's {@code pattern}.
 */
final class Formats {
    private Formats() {}

    /** The {@code format} values this release checks. */
    static final List<String> NAMES = Arrays.asList("date-time", "date", "semver");

    /** Whether text meets a format, which any text does for one this release does not read. */
    static boolean matches(Object format, String text) {
        if ("date-time".equals(format)) return Conditions.getPortableTimestamp(text) != null;
        // A day that exists, in the years timestamps cover.
        if ("date".equals(format)) {
            return text.length() == 10 && Conditions.getPortableTimestamp(text + "T00:00:00Z") != null;
        }
        if ("semver".equals(format)) return CompareVersions.isValidVersion(text);
        return true;
    }
}

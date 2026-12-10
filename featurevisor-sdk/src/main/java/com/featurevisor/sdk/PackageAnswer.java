package com.featurevisor.sdk;

/**
 * What a package's callback answers for {@link FeaturevisorModuleApi#evaluate}: its own reason,
 * such as {@code valid}, and its details. The SDK builds the evaluation from it, so one answer
 * can be shared. To fail, throw, rather than answer {@code error}.
 */
public final class PackageAnswer {
    private final String reason;
    private final Object details;

    public PackageAnswer(String reason) {
        this(reason, null);
    }

    public PackageAnswer(String reason, Object details) {
        this.reason = reason;
        this.details = details;
    }

    public String getReason() { return reason; }

    public Object getDetails() { return details; }
}

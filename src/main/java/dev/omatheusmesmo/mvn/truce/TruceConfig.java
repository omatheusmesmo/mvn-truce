package dev.omatheusmesmo.mvn.truce;

import java.time.Duration;
import java.util.Map;
import java.util.OptionalLong;

/**
 * @param reserve         memory to leave for everything else, in megabytes; a tenth of the total when empty
 * @param limit           whether a build joins the group with the shared memory limit
 * @param limitSize       megabytes for one more limit, which only this build has
 * @param sharedReserve   the reserve behind the shared limit, which no single build can change
 * @param group           name of the group that has the shared limit
 * @param defaultEstimate megabytes to ask for when nothing is known about the build
 */
record TruceConfig(
        TruceMode mode,
        OptionalLong reserve,
        boolean limit,
        OptionalLong limitSize,
        OptionalLong sharedReserve,
        String group,
        long defaultEstimate,
        Duration maxWait,
        TimeoutAction onTimeout,
        ReportMode report) {

    private static final long SMALLEST_DEFAULT_RESERVE = 1024;

    static TruceConfig defaults() {
        return new TruceConfig(
                TruceMode.AUTO,
                OptionalLong.empty(),
                true,
                OptionalLong.empty(),
                OptionalLong.empty(),
                "mvntruce",
                2048,
                Duration.ofMinutes(10),
                TimeoutAction.RUN,
                ReportMode.AUTO);
    }

    boolean activeIn(Map<String, String> environment) {
        return switch (mode) {
            case ON -> true;
            case OFF -> false;
            case AUTO -> isFalse(environment.getOrDefault("CI", ""));
        };
    }

    private static boolean isFalse(String variable) {
        return variable.isBlank() || variable.trim().equalsIgnoreCase("false");
    }

    /** A build with a limit of its own must not wait for memory that it can never use. */
    long estimateOf(long expected) {
        return Math.min(expected, limitSize.orElse(expected));
    }

    long reserveOf(long total) {
        return orDefault(reserve, total);
    }

    long sharedLimitOf(long total) {
        return total - orDefault(sharedReserve, total);
    }

    private static long orDefault(OptionalLong reserve, long total) {
        return reserve.orElseGet(() -> Math.max(SMALLEST_DEFAULT_RESERVE, total / 10));
    }
}

package dev.omatheusmesmo.mvn.truce;

import java.time.Duration;
import java.util.OptionalLong;

/**
 * @param reserve         memory to leave for everything else, in megabytes; a tenth of the total when empty
 * @param limit           whether a build gets a memory limit of its own
 * @param limitSize       megabytes for that limit; what was free when the build started when empty
 * @param defaultEstimate megabytes to ask for when nothing is known about the build
 */
record TruceConfig(
        TruceMode mode,
        OptionalLong reserve,
        boolean limit,
        OptionalLong limitSize,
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
                2048,
                Duration.ofMinutes(10),
                TimeoutAction.RUN,
                ReportMode.AUTO);
    }

    /** Never below the estimate, which a build that starts without room is still expected to use. */
    long limitOf(long free, long estimate) {
        return limitSize.orElseGet(() -> Math.max(free, estimate));
    }

    long reserveOf(long total) {
        return reserve.orElseGet(() -> Math.max(SMALLEST_DEFAULT_RESERVE, total / 10));
    }
}

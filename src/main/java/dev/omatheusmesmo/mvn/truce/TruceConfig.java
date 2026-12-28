package dev.omatheusmesmo.mvn.truce;

import java.time.Duration;
import java.util.OptionalLong;

/**
 * @param reserve         memory to leave for everything else, in megabytes; a tenth of the total when empty
 * @param defaultEstimate megabytes to ask for when nothing is known about the build
 */
record TruceConfig(
        TruceMode mode,
        OptionalLong reserve,
        long defaultEstimate,
        Duration maxWait,
        TimeoutAction onTimeout,
        ReportMode report) {

    private static final long SMALLEST_DEFAULT_RESERVE = 1024;

    static TruceConfig defaults() {
        return new TruceConfig(
                TruceMode.AUTO,
                OptionalLong.empty(),
                2048,
                Duration.ofMinutes(10),
                TimeoutAction.RUN,
                ReportMode.AUTO);
    }

    long reserveOf(long total) {
        return reserve.orElseGet(() -> Math.max(SMALLEST_DEFAULT_RESERVE, total / 10));
    }
}

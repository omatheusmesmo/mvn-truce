package dev.omatheusmesmo.mvn.truce;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * Samples the memory of the build and remembers which steps were running at each peak. With parallel modules the
 * memory cannot be split between the steps, so all of them get the total.
 */
final class MemoryRecorder implements AutoCloseable {

    private static final String TOGETHER = " + ";

    private final LongSupplier usage;
    private final LongSupplier available;
    private final Set<String> activeSteps = ConcurrentHashMap.newKeySet();
    private final Map<String, Long> peaks = new ConcurrentHashMap<>();
    private final ScheduledExecutorService sampler = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "mvn-truce-memory");
        thread.setDaemon(true);
        return thread;
    });
    private long peak;
    private long highestDuringSteps;
    private String highestSteps = "";
    private long lowestAvailable = Long.MAX_VALUE;

    MemoryRecorder(LongSupplier usage, LongSupplier available) {
        this.usage = usage;
        this.available = available;
    }

    /** @param peak gets the highest value so far after each sample */
    void start(long periodMillis, LongConsumer peak) {
        sampler.scheduleWithFixedDelay(() -> peak.accept(sample()), 0, periodMillis, TimeUnit.MILLISECONDS);
    }

    void stepStarted(String step) {
        activeSteps.add(step);
    }

    void stepFinished(String step) {
        activeSteps.remove(step);
    }

    /** Returns the highest value so far. */
    synchronized long sample() {
        List<String> steps = activeSteps.stream().sorted().toList();
        long used = usage.getAsLong();
        lowestAvailable = Math.min(lowestAvailable, available.getAsLong());
        steps.forEach(step -> peaks.merge(step, used, Math::max));
        peak = Math.max(peak, used);
        if (!steps.isEmpty() && used > highestDuringSteps) {
            highestDuringSteps = used;
            highestSteps = String.join(TOGETHER, steps);
        }
        return peak;
    }

    synchronized Recording recording() {
        List<StepPeak> steps = peaks.entrySet().stream()
                .map(entry -> new StepPeak(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparingLong(StepPeak::megabytes).reversed().thenComparing(StepPeak::step))
                .toList();
        return new Recording(peak, highestSteps, lowestAvailable, steps);
    }

    @Override
    public void close() {
        sampler.shutdownNow();
    }

    record StepPeak(String step, long megabytes) {
    }

    /** @param highestSteps the steps running at the highest sample taken during any step */
    record Recording(long peak, String highestSteps, long lowestAvailable, List<StepPeak> steps) {

        /** Whether one of these steps ran, which are {@link #highestSteps} of another build. */
        boolean reached(String others) {
            List<String> wanted = List.of(others.split(Pattern.quote(TOGETHER)));
            return steps.stream().map(StepPeak::step).anyMatch(wanted::contains);
        }
    }
}

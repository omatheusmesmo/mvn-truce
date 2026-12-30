package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Properties;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The most memory that recent builds used, so the next one of the same kind can ask for it.
 *
 * <p>A build asks for the highest of the last five peaks, after taking a quarter off an older one for each build since.
 * After a build that ran out of memory, whose peak nobody knows, it asks for half as much again until one succeeds.
 */
final class PeakHistory {

    private static final int KEPT = 5;
    private static final double LEFT_AFTER_EACH_BUILD = 0.75;
    private static final double RAISE = 1.5;
    private static final double MARGIN_OF_A_NEW_KIND = 1.25;

    /** How long a kind of build is remembered that nobody runs any more. */
    static final Duration REMEMBERED = Duration.ofDays(60);

    private static final String PROJECT = "project";
    private static final String MODULES = "modules";
    private static final String BUILD = "build";
    private static final String RUNS_TESTS = "runs-tests";
    private static final String LONG_RUNNING = "long-running";
    private static final String PEAKS = "peaks-mb";
    private static final String RAISED = "raised-mb";
    private static final String HIGHEST_STEPS = "highest-steps";

    private final Path directory;
    private final long highestRaise;

    /** @param highestRaise up to how many megabytes a build asks for more than what was seen */
    PeakHistory(Path home, long highestRaise) {
        this.directory = home.resolve("peaks");
        this.highestRaise = highestRaise;
    }

    /**
     * Uses the same kind of build when it is known, or else the builds of the project that also run all tests, selected
     * ones or none. Selected and all tests stand in for each other when only one of them is known. Development modes
     * count only for themselves. A new kind never asks for more than its own {@code -Xmx} lets it use.
     */
    OptionalLong estimate(BuildKind kind) throws IOException {
        OptionalLong exact = estimate(known(file(kind), kind));
        if (exact.isPresent()) {
            return exact;
        }
        List<Long> similar = new ArrayList<>();
        List<Long> others = new ArrayList<>();
        for (Path file : PropertyFiles.list(directory)) {
            Properties properties = known(file, kind);
            if (kind.project().equals(properties.getProperty(PROJECT))
                    && Boolean.toString(kind.runsTests()).equals(properties.getProperty(RUNS_TESTS))
                    && "false".equals(properties.getProperty(LONG_RUNNING))) {
                boolean selected = BuildKind.runsSelectedTests(properties.getProperty(BUILD, ""));
                estimate(properties).ifPresent(selected == kind.runsSelectedTests() ? similar::add : others::add);
            }
        }
        List<Long> peaks = similar.isEmpty() ? others : similar;
        return peaks.isEmpty()
                ? OptionalLong.empty()
                : OptionalLong.of(Math.min(expectedOfANewKind(peaks), kind.highest().orElse(Long.MAX_VALUE)));
    }

    /**
     * A margin over what three of four similar builds stay within. The largest one would make every new choice of
     * modules or tests wait for the memory of the whole project.
     */
    private long expectedOfANewKind(List<Long> peaks) {
        long usual = peaks.stream().sorted().toList().get(peaks.size() * 3 / 4);
        return Math.max(usual, Math.min(highestRaise, Math.round(MARGIN_OF_A_NEW_KIND * usual)));
    }

    /**
     * Forgets what nobody used for a long time, and says that this kind is in use. That also leaves a description of it
     * for the build that finds the ticket of this one, if this one is killed. A failure costs only what is learned.
     */
    void begin(BuildKind kind, Instant now) {
        Path file = file(kind);
        try {
            for (Path other : PropertyFiles.list(directory)) {
                if (!other.equals(file) && PropertyFiles.age(other, now).compareTo(REMEMBERED) > 0) {
                    Files.deleteIfExists(other);
                }
            }
            PropertyFiles.deleteUnfinished(directory, now);
            if (Files.exists(file)) {
                Files.setLastModifiedTime(file, FileTime.from(now));
            } else {
                PropertyFiles.write(file, describe(new Properties(), kind));
            }
        } catch (IOException e) {
            return;
        }
    }

    /**
     * A build that failed before the step that usually needs the most tells nothing, unless it needed even more than
     * expected.
     *
     * @param asked what the build asked for
     */
    void record(BuildKind kind, Outcome outcome, MemoryRecorder.Recording recording, long asked) throws IOException {
        Properties properties = describe(known(file(kind), kind), kind);
        long peak = recording.peak();
        long expected = Math.max(asked, estimate(properties).orElse(0));
        boolean stoppedEarly = outcome == Outcome.FAILED
                && !recording.reached(properties.getProperty(HIGHEST_STEPS, ""))
                && peak <= expected;
        if (peak <= 0 || stoppedEarly) {
            return;
        }
        if (outcome == Outcome.OUT_OF_MEMORY) {
            raise(properties, raised(peak, asked));
        } else {
            add(properties, peak);
            properties.remove(RAISED);
        }
        if (outcome == Outcome.SUCCEEDED) {
            properties.setProperty(HIGHEST_STEPS, recording.highestSteps());
        }
        PropertyFiles.write(file(kind), properties);
    }

    /**
     * Takes over what a build saw until it was killed. It would have used at least as much, and more when the kernel
     * killed something for lack of memory in that time.
     *
     * @param kernelKills how many processes the kernel ended since the computer started
     */
    void learnFrom(Ticket killed, long kernelKills) throws IOException {
        Path file = file(killed.kind());
        Ticket.Seen seen = killed.seen();
        if (seen.peak() <= 0 || !Files.exists(file)) {
            return;
        }
        Properties properties = PropertyFiles.read(file);
        boolean outOfMemory = kernelKills > seen.kernelKills();
        long needed = outOfMemory ? raised(seen.peak(), killed.estimate()) : seen.peak();
        if (needed > estimate(properties).orElse(0)) {
            raise(properties, needed);
            PropertyFiles.write(file, properties);
        }
    }

    private long raised(long peak, long asked) {
        return Math.max(peak, Math.min(highestRaise, Math.round(RAISE * Math.max(peak, asked))));
    }

    /** Returns how many kinds of builds it knew. */
    int forget(Predicate<String> project) throws IOException {
        int forgotten = 0;
        for (Path file : PropertyFiles.list(directory)) {
            if (project.test(PropertyFiles.read(file).getProperty(PROJECT, "")) && Files.deleteIfExists(file)) {
                forgotten++;
            }
        }
        return forgotten;
    }

    private static OptionalLong estimate(Properties properties) {
        List<Long> peaks = peaks(properties);
        double highest = numbers(properties.getProperty(RAISED, "")).stream().findFirst().orElse(0L);
        double left = 1;
        for (int build = peaks.size() - 1; build >= 0; build--) {
            highest = Math.max(highest, peaks.get(build) * left);
            left *= LEFT_AFTER_EACH_BUILD;
        }
        return highest > 0 ? OptionalLong.of(Math.round(highest)) : OptionalLong.empty();
    }

    /** Nothing when the project has less than half of the modules it had, since it then needs far less. */
    private static Properties known(Path file, BuildKind kind) {
        Properties properties = PropertyFiles.read(file);
        long before = numbers(properties.getProperty(MODULES, "")).stream().findFirst().orElse(0L);
        return kind.modules() * 2L < before ? new Properties() : properties;
    }

    private static Properties describe(Properties properties, BuildKind kind) {
        properties.setProperty(PROJECT, kind.project());
        properties.setProperty(MODULES, Integer.toString(kind.modules()));
        properties.setProperty(BUILD, kind.description());
        properties.setProperty(RUNS_TESTS, Boolean.toString(kind.runsTests()));
        properties.setProperty(LONG_RUNNING, Boolean.toString(kind.longRunning()));
        return properties;
    }

    private static void raise(Properties properties, long megabytes) {
        properties.setProperty(RAISED, Long.toString(megabytes));
    }

    private static void add(Properties properties, long peak) {
        List<Long> peaks = new ArrayList<>(peaks(properties));
        peaks.add(peak);
        properties.setProperty(PEAKS, peaks.stream()
                .skip(Math.max(0, peaks.size() - KEPT))
                .map(String::valueOf)
                .collect(Collectors.joining(",")));
    }

    private static List<Long> peaks(Properties properties) {
        return numbers(properties.getProperty(PEAKS, ""));
    }

    /** Without what is damaged. */
    private static List<Long> numbers(String text) {
        return Stream.of(text.split(",")).map(PeakHistory::parse).filter(Objects::nonNull).toList();
    }

    private static Long parse(String value) {
        try {
            long number = Long.parseLong(value.trim());
            return number > 0 ? number : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Path file(BuildKind kind) {
        return file(kind.key());
    }

    private Path file(String key) {
        return directory.resolve(key + PropertyFiles.SUFFIX);
    }

    enum Outcome {
        SUCCEEDED,
        /** Also when a JVM reached its own limit, because more free memory would not have helped it. */
        FAILED,
        OUT_OF_MEMORY
    }
}

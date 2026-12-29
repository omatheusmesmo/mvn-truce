package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Properties;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import java.util.stream.Stream;

/** The most memory that recent builds used, so the next one of the same kind can ask for it. */
final class PeakHistory {

    private static final int KEPT = 5;

    private final Path directory;

    PeakHistory(Path home) {
        this.directory = home.resolve("peaks");
    }

    /**
     * Uses the same kind of build when it is known, or else the largest build of the project that also runs, or skips,
     * tests. Development modes count only for themselves.
     */
    OptionalLong estimate(BuildKind kind) throws IOException {
        OptionalLong exact = peaks(PropertyFiles.read(file(kind))).max();
        if (exact.isPresent()) {
            return exact;
        }
        List<Long> others = new ArrayList<>();
        for (Path file : PropertyFiles.list(directory)) {
            Properties properties = PropertyFiles.read(file);
            if (kind.project().equals(properties.getProperty("project"))
                    && Boolean.toString(kind.runsTests()).equals(properties.getProperty("runs-tests"))
                    && "false".equals(properties.getProperty("long-running"))) {
                peaks(properties).max().ifPresent(others::add);
            }
        }
        return others.stream().mapToLong(Long::longValue).max();
    }

    /**
     * A failed build may have stopped early, so it only counts when it needed more than expected.
     *
     * @param expected what the build asked for
     */
    void record(BuildKind kind, long peak, long expected, boolean failed) throws IOException {
        Properties properties = PropertyFiles.read(file(kind));
        List<Long> peaks = new ArrayList<>(peaks(properties).boxed().toList());
        long highest = peaks.stream().mapToLong(Long::longValue).max().orElse(0);
        if (peak <= 0 || failed && peak <= Math.max(highest, expected)) {
            return;
        }
        peaks.add(peak);
        List<Long> recent = peaks.subList(Math.max(0, peaks.size() - KEPT), peaks.size());
        properties.setProperty("project", kind.project());
        properties.setProperty("build", kind.description());
        properties.setProperty("runs-tests", Boolean.toString(kind.runsTests()));
        properties.setProperty("long-running", Boolean.toString(kind.longRunning()));
        properties.setProperty("peaks-mb", recent.stream().map(String::valueOf).collect(Collectors.joining(",")));
        PropertyFiles.write(file(kind), properties);
    }

    private static LongStream peaks(Properties properties) {
        return Stream.of(properties.getProperty("peaks-mb", "").split(","))
                .map(PeakHistory::parse)
                .filter(Objects::nonNull)
                .mapToLong(Long::longValue);
    }

    private static Long parse(String value) {
        try {
            return Long.valueOf(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Path file(BuildKind kind) {
        String key = kind.project() + "\n" + kind.description();
        return directory.resolve(
                UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)) + PropertyFiles.SUFFIX);
    }
}

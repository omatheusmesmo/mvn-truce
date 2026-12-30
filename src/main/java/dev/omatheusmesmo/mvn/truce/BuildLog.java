package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * One line for each build that ended, in one file per day. It holds neither directories nor arguments.
 *
 * <p>Builds append without a lock, because the system does not mix short lines that are written at once. Each version
 * ignores the fields that it does not know.
 */
final class BuildLog {

    static final int DAYS_KEPT = 60;

    private static final String SUFFIX = ".log";

    private final Path directory;

    BuildLog(Path home) {
        this.directory = home.resolve("history");
    }

    /** Never a reason to fail, since the build itself is done. */
    void add(Entry entry, Instant now) {
        LocalDate today = LocalDate.ofInstant(now, ZoneOffset.UTC);
        Path file = directory.resolve(today + SUFFIX);
        try {
            if (!Files.exists(file)) {
                Files.createDirectories(directory);
                deleteBefore(today.minusDays(DAYS_KEPT));
            }
            Files.write(
                    file,
                    (entry.toLine() + "\n").getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException e) {
            return;
        }
    }

    /** The builds that started since then, the oldest first and without damaged lines. */
    List<Entry> since(Instant start) throws IOException {
        LocalDate first = LocalDate.ofInstant(start, ZoneOffset.UTC);
        List<Entry> entries = new ArrayList<>();
        for (Path file : files()) {
            if (day(file).filter(day -> !day.isBefore(first)).isPresent()) {
                String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
                text.lines().map(Entry::from).flatMap(Optional::stream).forEach(entries::add);
            }
        }
        return entries.stream()
                .filter(entry -> !entry.started().isBefore(start))
                .sorted(Comparator.comparing(Entry::started))
                .toList();
    }

    private void deleteBefore(LocalDate first) throws IOException {
        for (Path file : files()) {
            if (day(file).filter(day -> day.isBefore(first)).isPresent()) {
                Files.deleteIfExists(file);
            }
        }
    }

    private List<Path> files() throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(directory)) {
            return files.toList();
        }
    }

    private static Optional<LocalDate> day(Path file) {
        String name = file.getFileName().toString();
        try {
            return name.endsWith(SUFFIX)
                    ? Optional.of(LocalDate.parse(name.substring(0, name.length() - SUFFIX.length())))
                    : Optional.empty();
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }

    enum End {
        SUCCEEDED,
        FAILED,
        /** The kernel ended one of its processes, or Maven reported that a process had no memory. */
        OUT_OF_MEMORY,
        /** Somebody or something ended the build itself. */
        STOPPED,
        /** It gave up in the queue. */
        NOT_STARTED,
        /** Somebody or something ended it while it waited, and it did not come back to its place. */
        LEFT_THE_QUEUE;

        String word() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * @param took        empty when nobody saw the end
     * @param waitedFor   what the build waited for at first, or nothing
     * @param free        megabytes that it could have used when it began to wait, when somebody saw it
     * @param withoutRoom whether it started although its memory was not free
     * @param asked       megabytes
     * @param peak        megabytes, or 0 when nothing was measured
     */
    record Entry(
            Instant started,
            Optional<Duration> took,
            String project,
            String agent,
            boolean longRunning,
            Duration waited,
            String waitedFor,
            Optional<Long> free,
            boolean withoutRoom,
            long asked,
            long peak,
            End end) {

        /** A build whose end nobody saw. It was found later through its ticket. */
        static Entry found(Ticket ticket) {
            Admission admission = new Admission(ticket.waited(), ticket.waitingFor().orElse(""), Optional.empty(), false);
            End end = ticket.running() ? End.STOPPED : End.LEFT_THE_QUEUE;
            return of(ticket, admission, ticket.seen().peak(), Optional.empty(), end);
        }

        static Entry of(Ticket ticket, Admission admission, long peak, Optional<Instant> ended, End end) {
            Instant started = ticket.startedAt().orElse(ticket.queuedAt());
            return new Entry(
                    started,
                    ended.map(time -> Duration.between(started, time)).filter(time -> !time.isNegative()),
                    ticket.project(),
                    ticket.agent(),
                    ticket.longRunning(),
                    admission.waited(),
                    admission.waitedFor(),
                    admission.free(),
                    admission.withoutRoom(),
                    ticket.estimate(),
                    peak,
                    end);
        }

        boolean hadToWait() {
            return waited.compareTo(Duration.ofSeconds(1)) >= 0;
        }

        /**
         * Whether the build waited for memory although there was room for what it then used, so that only a wrong
         * estimate held it. A build that did not succeed may have ended before it used the most.
         */
        boolean waitedInVain() {
            boolean known = waitedFor.equals("memory") && end == End.SUCCEEDED && peak > 0;
            return hadToWait() && known && free.filter(room -> peak <= room).isPresent();
        }

        String toLine() {
            return String.join(
                    "\t",
                    "started=" + started,
                    "took=" + took.map(Duration::toString).orElse(""),
                    "project=" + inOneField(project),
                    "agent=" + inOneField(agent),
                    "long-running=" + longRunning,
                    "waited=" + waited,
                    "waited-for=" + waitedFor,
                    "free-mb=" + free.map(String::valueOf).orElse(""),
                    "without-room=" + withoutRoom,
                    "asked-mb=" + asked,
                    "peak-mb=" + peak,
                    "end=" + end);
        }

        static Optional<Entry> from(String line) {
            Map<String, String> fields = new HashMap<>();
            for (String field : line.split("\t")) {
                int equals = field.indexOf('=');
                if (equals > 0) {
                    fields.put(field.substring(0, equals), field.substring(equals + 1));
                }
            }
            try {
                return Optional.of(new Entry(
                        Instant.parse(fields.getOrDefault("started", "")),
                        Optional.of(fields.getOrDefault("took", ""))
                                .filter(text -> !text.isEmpty())
                                .map(Duration::parse),
                        fields.getOrDefault("project", "unknown"),
                        fields.getOrDefault("agent", ""),
                        Boolean.parseBoolean(fields.get("long-running")),
                        Duration.parse(fields.getOrDefault("waited", "PT0S")),
                        fields.getOrDefault("waited-for", ""),
                        Optional.of(fields.getOrDefault("free-mb", ""))
                                .filter(text -> !text.isEmpty())
                                .map(Long::valueOf),
                        Boolean.parseBoolean(fields.get("without-room")),
                        Long.parseLong(fields.getOrDefault("asked-mb", "0")),
                        Long.parseLong(fields.getOrDefault("peak-mb", "0")),
                        End.valueOf(fields.getOrDefault("end", ""))));
            } catch (DateTimeParseException | IllegalArgumentException e) {
                return Optional.empty();
            }
        }

        private static String inOneField(String text) {
            return text.replaceAll("\\p{Cntrl}", " ");
        }
    }
}

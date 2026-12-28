package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The builds of this user, one file each. A build that was killed leaves a file that nobody counts. Neither does a build
 * count for the ones in another process id namespace, which cannot tell whether it still runs.
 */
final class TicketStore {

    private static final Duration ABANDONED = Duration.ofDays(1);

    private final Path directory;
    private final String namespace;

    TicketStore(Path home) {
        this(home, ProcessTable.namespace());
    }

    TicketStore(Path home, String namespace) {
        this.directory = home.resolve("builds");
        this.namespace = namespace;
    }

    /** Runs a decision while no other build can take one. */
    <T> T exclusively(Action<T> action) throws IOException {
        Files.createDirectories(directory);
        try (FileChannel channel = FileChannel.open(
                        directory.resolve("decisions.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                FileLock lock = channel.lock()) {
            return action.run();
        }
    }

    void save(Ticket ticket) throws IOException {
        PropertyFiles.write(file(ticket.pid()), ticket.toProperties());
    }

    void remove(long pid) throws IOException {
        Files.deleteIfExists(file(pid));
    }

    List<Ticket> alive() throws IOException {
        List<Ticket> tickets = new ArrayList<>();
        for (Path file : PropertyFiles.list(directory)) {
            alive(file).ifPresent(tickets::add);
        }
        return tickets;
    }

    /** Deletes old files of builds that were killed, also the ones of a sandbox that no longer exists. */
    void clean(Instant now) throws IOException {
        for (Path file : PropertyFiles.list(directory)) {
            if (lastModified(file).plus(ABANDONED).isBefore(now) && alive(file).isEmpty()) {
                Files.deleteIfExists(file);
            }
        }
    }

    private Optional<Ticket> alive(Path file) {
        return Optional.of(file)
                .filter(candidate -> candidate.getFileName().toString().startsWith(namespace + "-"))
                .flatMap(candidate -> Ticket.from(PropertyFiles.read(candidate)))
                .filter(Ticket::alive);
    }

    /** Another build can delete the file at any time. */
    private static Instant lastModified(Path file) throws IOException {
        try {
            return Files.getLastModifiedTime(file).toInstant();
        } catch (NoSuchFileException e) {
            return Instant.MAX.minus(ABANDONED);
        }
    }

    /** Whether a build that is already admitted started this process, directly or not. */
    boolean insideAnotherBuild(ProcessHandle process) throws IOException {
        List<Long> builds = alive().stream().map(Ticket::pid).toList();
        Optional<ProcessHandle> ancestor = process.parent();
        while (ancestor.isPresent()) {
            if (builds.contains(ancestor.get().pid())) {
                return true;
            }
            ancestor = ancestor.get().parent();
        }
        return false;
    }

    private Path file(long pid) {
        return directory.resolve(namespace + "-" + pid + PropertyFiles.SUFFIX);
    }

    interface Action<T> {
        T run() throws IOException;
    }
}

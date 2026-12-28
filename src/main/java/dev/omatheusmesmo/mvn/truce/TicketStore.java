package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** The builds of this user, one file each. A build that was killed leaves a file that nobody counts. */
final class TicketStore {

    private static final Duration ABANDONED = Duration.ofDays(1);

    private final Path directory;

    TicketStore(Path home) {
        this.directory = home.resolve("builds");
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
            Optional<Ticket> ticket = Ticket.from(PropertyFiles.read(file)).filter(Ticket::alive);
            ticket.ifPresent(tickets::add);
        }
        return tickets;
    }

    /** Deletes old files of builds that were killed. */
    void clean(Instant now) throws IOException {
        for (Path file : PropertyFiles.list(directory)) {
            Optional<Ticket> ticket = Ticket.from(PropertyFiles.read(file));
            if (ticket.isPresent()
                    && !ticket.get().alive()
                    && ticket.get().queuedAt().plus(ABANDONED).isBefore(now)) {
                Files.deleteIfExists(file);
            }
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
        return directory.resolve(pid + PropertyFiles.SUFFIX);
    }

    interface Action<T> {
        T run() throws IOException;
    }
}

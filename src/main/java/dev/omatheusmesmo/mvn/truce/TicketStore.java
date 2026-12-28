package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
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
    private static final Duration LONGEST_LOCK = Duration.ofSeconds(10);
    private static final long LOCK_PAUSE_MILLIS = 10;

    private final Path directory;
    private final String namespace;
    private final Duration longestLock;

    TicketStore(Path home) {
        this(home, ProcessTable.namespace());
    }

    TicketStore(Path home, String namespace) {
        this(home, namespace, LONGEST_LOCK);
    }

    TicketStore(Path home, String namespace, Duration longestLock) {
        this.directory = home.resolve("builds");
        this.namespace = namespace;
        this.longestLock = longestLock;
    }

    /**
     * Runs a decision while no other build can take one. A decision takes milliseconds, so a lock that stays taken
     * belongs to a process that hangs, and waiting longer would make this build hang with it.
     */
    <T> T exclusively(Action<T> action) throws IOException, InterruptedException {
        Files.createDirectories(directory);
        Path file = directory.resolve("decisions.lock");
        long began = System.nanoTime();
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            while (true) {
                try (FileLock lock = tryLock(channel)) {
                    if (lock != null) {
                        return action.run();
                    }
                }
                if (System.nanoTime() - began > longestLock.toNanos()) {
                    throw new IOException("another process has held " + file + " for "
                            + Messages.format(longestLock));
                }
                Thread.sleep(LOCK_PAUSE_MILLIS);
            }
        }
    }

    /** Null while the lock is taken, also by another build of this process. */
    private static FileLock tryLock(FileChannel channel) throws IOException {
        try {
            return channel.tryLock();
        } catch (OverlappingFileLockException e) {
            return null;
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

    /**
     * Deletes the files of builds that ended without doing it. A file that says nothing about a process of this
     * namespace, for example the one of a sandbox, goes when it is old. Needs the lock, or it could delete the new file
     * of a process that got the id of an old one.
     */
    void clean(Instant now) throws IOException {
        for (Path file : PropertyFiles.list(directory)) {
            Optional<Ticket> ticket = read(file);
            if (ticket.isPresent() ? !ticket.get().alive() : isOld(file, now)) {
                delete(file);
            }
        }
    }

    private Optional<Ticket> alive(Path file) {
        return read(file).filter(Ticket::alive);
    }

    /** Empty for a damaged file and for the ones of other namespaces. */
    private Optional<Ticket> read(Path file) {
        return Optional.of(file)
                .filter(candidate -> candidate.getFileName().toString().startsWith(namespace + "-"))
                .flatMap(candidate -> Ticket.from(PropertyFiles.read(candidate)));
    }

    /** Another build can delete the file at any time. */
    private static boolean isOld(Path file, Instant now) {
        try {
            return Files.getLastModifiedTime(file).toInstant().plus(ABANDONED).isBefore(now);
        } catch (IOException e) {
            return false;
        }
    }

    /** A file that cannot be deleted does no harm, and must not stop a build. */
    private static void delete(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            return;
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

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
import java.util.OptionalLong;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The builds of this user, one file each. A build that was killed leaves a file that nobody counts. When it was still
 * waiting, the file keeps its place for a while, because coding agents stop a command that takes long and start it
 * again. Neither does a build count for the ones in another process id namespace, which cannot tell whether it still
 * runs.
 *
 * <p>Several versions of this extension can use the same files at the same time. Each one ignores the properties that
 * it does not know, and can do without the ones that an older version does not write.
 */
final class TicketStore {

    private static final Duration ABANDONED = Duration.ofDays(1);
    static final Duration PLACE_KEPT = Duration.ofMinutes(5);
    private static final Duration LONGEST_LOCK = Duration.ofSeconds(10);
    private static final long LOCK_PAUSE_MILLIS = 10;
    private static final String BOOT = "boot";

    private final Path directory;
    private final String namespace;
    private final Duration longestLock;
    private final String boot = ProcessTable.boot();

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

    <T> T exclusively(Action<T> action) throws IOException, InterruptedException {
        return exclusively(longestLock, action);
    }

    /**
     * Runs a decision while no other build can take one. A decision takes milliseconds, so a lock that stays taken
     * belongs to a process that hangs, and waiting longer would make this build hang with it.
     *
     * @throws LockedException when the lock stayed taken for that long, and nothing ran
     */
    <T> T exclusively(Duration patience, Action<T> action) throws IOException, InterruptedException {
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
                if (System.nanoTime() - began > patience.toNanos()) {
                    throw new LockedException(file, ProcessTable.lockHolder(file));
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
        Properties properties = ticket.toProperties();
        properties.setProperty(BOOT, boot);
        PropertyFiles.write(file(ticket), properties);
    }

    void remove(Ticket ticket) throws IOException {
        Files.deleteIfExists(file(ticket));
    }

    List<Ticket> alive() throws IOException {
        List<Ticket> tickets = new ArrayList<>();
        for (Path file : PropertyFiles.list(directory)) {
            alive(file).ifPresent(tickets::add);
        }
        return tickets;
    }

    /**
     * Deletes the files of builds that ended without doing it. The ones of other namespaces, for example of a sandbox,
     * go when they are old, and a damaged one goes with the process in its name. Needs the lock, or it could delete the
     * new file of a process that got the id of an old one.
     *
     * @return the builds that ran until they were killed, and the ones that left the queue and did not come back
     */
    List<Ticket> clean(Instant now) throws IOException {
        List<Ticket> ended = new ArrayList<>();
        for (Path file : PropertyFiles.list(directory)) {
            Optional<Ticket> ticket = read(file);
            boolean useless = ticket.isPresent()
                    ? !ticket.get().alive() && !(ticket.get().waitsForItsTurn() && writtenWithin(PLACE_KEPT, file, now))
                    : isOfEndedProcess(file) || !writtenWithin(ABANDONED, file, now);
            if (useless) {
                delete(file);
                ticket.filter(build -> !build.inside()).ifPresent(ended::add);
            }
        }
        PropertyFiles.deleteUnfinished(directory, now);
        return ended;
    }

    /** The oldest place that the same build left when it was stopped before its turn came. */
    Optional<Ticket> placeOf(Ticket build, Instant now) throws IOException {
        List<Ticket> places = new ArrayList<>();
        for (Path file : PropertyFiles.list(directory)) {
            read(file).filter(ticket -> ticket.waitsForItsTurn() && build.repeats(ticket) && !ticket.alive())
                    .filter(ticket -> writtenWithin(PLACE_KEPT, file, now))
                    .ifPresent(places::add);
        }
        return places.stream().min(Ticket.ARRIVAL);
    }

    private Optional<Ticket> alive(Path file) {
        return read(file).filter(Ticket::alive);
    }

    /** Empty for a damaged file and for the ones of other namespaces. */
    private Optional<Ticket> read(Path file) {
        return Optional.of(file)
                .filter(candidate -> candidate.getFileName().toString().startsWith(namespace + "-"))
                .map(PropertyFiles::read)
                .flatMap(this::ticket);
    }

    private Optional<Ticket> ticket(Properties properties) {
        boolean sameStart = properties.getProperty(BOOT, boot).equals(boot);
        return Ticket.from(properties).map(ticket -> sameStart ? ticket : ticket.ofAnEarlierStart());
    }

    private boolean isOfEndedProcess(Path file) {
        Matcher name = Pattern.compile(namespace + "-(\\d{1,18})\\D.*").matcher(file.getFileName().toString());
        return name.matches() && ProcessTable.start(Long.parseLong(name.group(1))).isEmpty();
    }

    /** Another build can delete the file at any time. */
    private static boolean writtenWithin(Duration period, Path file, Instant now) {
        try {
            return PropertyFiles.age(file, now).abs().compareTo(period) < 0;
        } catch (IOException e) {
            return true;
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

    /**
     * The builds that this process belongs to: the ones of the processes that started it, and its own, which it has
     * without asking for it when it is the command that {@code run} started.
     */
    List<Ticket> enclosing(ProcessHandle process) throws IOException {
        Set<Long> family = Stream.iterate(
                        Optional.of(process), Optional::isPresent, member -> member.flatMap(ProcessHandle::parent))
                .flatMap(Optional::stream)
                .map(ProcessHandle::pid)
                .collect(Collectors.toSet());
        return alive().stream().filter(ticket -> family.contains(ticket.pid())).toList();
    }

    private Path file(Ticket ticket) {
        return directory.resolve(namespace + "-" + ticket.id() + PropertyFiles.SUFFIX);
    }

    interface Action<T> {
        T run() throws IOException;
    }

    /** Another process has the lock of the queue and does not give it back. */
    static final class LockedException extends IOException {

        private static final long serialVersionUID = 1L;

        private final transient OptionalLong holder;

        LockedException(Path file, OptionalLong holder) {
            super(describe(holder) + " holds " + file);
            this.holder = holder;
        }

        boolean heldBy(long pid) {
            return holder.equals(OptionalLong.of(pid));
        }

        private static String describe(OptionalLong holder) {
            return holder.isPresent()
                    ? "process " + holder.getAsLong() + " (" + ProcessTable.name(holder.getAsLong()) + ")"
                    : "another process";
        }
    }
}

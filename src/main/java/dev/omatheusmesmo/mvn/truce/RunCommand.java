package dev.omatheusmesmo.mvn.truce;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Runs any command like a build. This process waits in the queue, measures and reports. It stays outside the group with
 * the memory limit and is not among the first that the kernel ends, so it can still tell what happened to the command.
 *
 * <p>Arguments can contain secrets, so nothing here stores or prints them.
 *
 * <p>Somebody can replace the jar while the command runs, and then classes that were not needed before are missing.
 * That is why this also catches {@link LinkageError}: the command and its exit code go first.
 */
final class RunCommand {

    /** What Java puts in place of bytes that are not text in the current locale. */
    private static final char UNREADABLE = '\uFFFD';

    private static final int REFUSED = 75;
    private static final int NOT_STARTED = 126;
    private static final int NOT_FOUND = 127;
    private static final int KILLED = 137;
    private static final int STOPPED = 143;
    private static final long POLL_MILLIS = 200;
    private static final Truce.Output ERRORS = new ErrorStream();

    private final List<String> command;
    private final Path directory;
    private final ChildProcess child = new ChildProcess();
    private volatile Optional<AdmittedBuild> build = Optional.empty();

    private RunCommand(List<String> command, Path directory) {
        this.command = command;
        this.directory = directory;
    }

    /** Returns the exit code. */
    static int run(List<String> command) throws InterruptedException {
        return new RunCommand(command, Workplace.realPath(Path.of(""))).run();
    }

    private int run() throws InterruptedException {
        if (!exists(command.get(0), directory.toFile(), System.getenv("PATH"))) {
            ERRORS.warn(Messages.PREFIX + "The command " + name(command) + " could not be started, because there is no"
                    + " program with this name. What only a shell knows, such as its functions and aliases, needs that"
                    + " shell: run -- bash -ic '...'");
            return NOT_FOUND;
        }
        Runtime.getRuntime().addShutdownHook(new Thread(this::stop, "mvn-truce-stop"));
        if (command.stream().anyMatch(argument -> argument.indexOf(UNREADABLE) >= 0)) {
            ERRORS.warn(Messages.PREFIX + "This locale cannot express all characters of the arguments, so the command"
                    + " gets others instead. LC_ALL=C.UTF-8 avoids that.");
        }
        Optional<MemoryLimit> limit = Optional.empty();
        try {
            Path root = root(directory);
            Optional<Truce> truce = Truce.open(new Properties(), root, ERRORS).filter(open -> !open.inside());
            if (truce.isPresent()) {
                build = Optional.of(truce.get().enter(work(command, directory, root)));
                limit = truce.get().limit();
            }
        } catch (Truce.NotStartedException e) {
            ERRORS.warn(e.getMessage());
            return REFUSED;
        } catch (IOException | RuntimeException | LinkageError e) {
            ERRORS.warn(Messages.off(e));
        }
        build.ifPresent(AdmittedBuild::measure);
        int exitCode = execute(limit);
        if (build.isPresent() && !child.stopped()) {
            end(build.get(), exitCode);
        }
        child.release();
        return exitCode;
    }

    private int execute(Optional<MemoryLimit> limit) throws InterruptedException {
        OutOfMemoryOrder order = new OutOfMemoryOrder();
        OptionalInt before = build.isPresent() ? order.raise() : OptionalInt.empty();
        try {
            start(limit);
        } catch (IOException e) {
            ERRORS.warn(Messages.PREFIX + "The command " + name(command) + " could not be started: " + reason(e));
            return NOT_STARTED;
        } finally {
            order.restore(before);
        }
        if (build.isPresent() && !child.stopped()) {
            handOver(build.get());
        }
        Optional<KillWatch> watch = Optional.empty();
        while (!child.ended(POLL_MILLIS)) {
            if (limit.isPresent()) {
                watch = watch(watch, limit.get());
            }
        }
        return child.exitCode().orElse(STOPPED);
    }

    /** Nothing that goes wrong here may end this process before the command. */
    private Optional<KillWatch> watch(Optional<KillWatch> known, MemoryLimit limit) {
        try {
            Optional<KillWatch> watch = known.or(() -> limit.watch(child.pid()));
            if (known.isEmpty()) {
                build.ifPresent(admitted -> admitted.watch(watch));
            }
            watch.ifPresent(KillWatch::kills);
            return watch;
        } catch (RuntimeException | LinkageError e) {
            return known;
        }
    }

    /** Something that only the way into the group needs may be missing, or leave no space for long arguments. */
    private void start(Optional<MemoryLimit> limit) throws IOException {
        if (limit.isPresent()) {
            try {
                child.start(limit.get().around(command));
                return;
            } catch (IOException e) {
                ERRORS.warn(Messages.PREFIX + "The command runs without the shared memory limit: " + reason(e));
            }
        }
        child.start(command);
    }

    /** What the system said, without the command, which the text of the exception itself can contain. */
    private static String reason(IOException e) {
        return e.getCause() == null ? "the system refused it" : e.getCause().getMessage();
    }

    /**
     * Whether there is something to wait for in the queue. A {@link Path} cannot hold every name in every locale, and a
     * {@link File} can.
     */
    static boolean exists(String program, File directory, String searchPath) {
        if (program.contains("/")) {
            return in(directory, program).exists();
        }
        return searchPath == null
                || Stream.of(searchPath.split(File.pathSeparator, -1))
                        .anyMatch(place -> new File(in(directory, place), program).isFile());
    }

    private static File in(File directory, String path) {
        File file = new File(path);
        return file.isAbsolute() ? file : new File(directory, path);
    }

    /** Without it the place in the queue is only as safe as this process. */
    private void handOver(AdmittedBuild admitted) throws InterruptedException {
        try {
            admitted.handOver(child.pid());
        } catch (IOException | RuntimeException | LinkageError e) {
            ERRORS.warn(Messages.PREFIX + "The command could not get its own place in the queue: " + e);
        }
    }

    private static void end(AdmittedBuild build, int exitCode) {
        try {
            build.end(
                    exitCode != 0,
                    recording -> Optional.of(recording.lowestAvailable())
                            .filter(lowest -> exitCode == KILLED)
                            .map(Messages::killedForUnknownReason)
                            .map(text -> new FailureAdvice.Advice(text, true)));
        } catch (IOException | RuntimeException | LinkageError e) {
            ERRORS.warn(Messages.PREFIX + "There is no report after a problem: " + e);
        }
    }

    /**
     * Runs when this process ends for any reason. After a signal the exit code is the one of the command, which may
     * have handled the signal in its own way, and only halting can still set it. A command that still waits leaves its
     * place in the queue behind, for the case that somebody starts it again.
     */
    private void stop() {
        OptionalInt exitCode = child.stop();
        try {
            if (build.isPresent() && exitCode.isPresent()) {
                build.get().stop();
            } else if (build.isPresent()) {
                build.get().leave();
            }
        } catch (IOException | RuntimeException | LinkageError e) {
            ERRORS.warn(Messages.PREFIX + "The queue file of this command could not be deleted: " + e);
        }
        if (exitCode.isPresent()) {
            Runtime.getRuntime().halt(exitCode.getAsInt());
        }
    }

    /** Commands get no turns for a directory, since nobody can tell where they write. */
    static Truce.Work work(List<String> command, Path directory, Path root) {
        Optional<GitRepository> git = GitRepository.around(directory);
        String place = git.map(GitRepository::common).orElse(root).toString();
        String relative = git.map(GitRepository::top).orElse(root).relativize(directory).toString();
        BuildKind kind = new BuildKind(
                place + ":" + name(command),
                1,
                "directory=" + relative + " command=" + fingerprint(command),
                false,
                false);
        return new Truce.Work(kind, name(command), Workplace.of(root), Set.of());
    }

    /** The nearest directory with settings for Maven, or else the one of the Git repository. */
    static Path root(Path directory) {
        for (Path parent = directory; parent != null; parent = parent.getParent()) {
            if (Files.isDirectory(parent.resolve(".mvn"))) {
                return parent;
            }
        }
        return GitRepository.around(directory).map(GitRepository::top).orElse(directory);
    }

    private static String name(List<String> command) {
        String program = command.get(0);
        String name = program.substring(program.lastIndexOf('/') + 1);
        return name.isEmpty() ? "command" : name;
    }

    private static String fingerprint(List<String> command) {
        try {
            byte[] text = String.join("\0", command).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The output of the command stays free of anything it did not print. */
    private static final class ErrorStream implements Truce.Output {

        @Override
        public void queue(String message) {
            System.err.println(message);
        }

        @Override
        public void warn(String message) {
            System.err.println(message);
        }

        @Override
        public void info(String message) {
            System.err.println(message);
        }
    }
}

package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;

/**
 * Runs any command like a build. This process waits in the queue, measures and reports. It stays outside the group with
 * the memory limit, so it can still tell what happened when the kernel ends the command.
 *
 * <p>Arguments can contain secrets, so nothing here stores or prints them.
 */
final class RunCommand {

    private static final int WRONG_USAGE = 64;
    private static final int REFUSED = 75;
    private static final int NOT_FOUND = 127;
    private static final int KILLED = 137;
    private static final long POLL_MILLIS = 200;
    private static final Truce.Output ERRORS = new ErrorStream();

    private final List<String> command;
    private final Path directory;
    private final ChildProcess child = new ChildProcess();

    private RunCommand(List<String> command, Path directory) {
        this.command = command;
        this.directory = directory;
    }

    /** Returns the exit code. */
    static int main(List<String> arguments) throws InterruptedException {
        if (arguments.size() < 2 || !arguments.get(0).equals("--")) {
            System.err.println("Usage: java -jar mvn-truce.jar run -- <command> [arguments]");
            return WRONG_USAGE;
        }
        return new RunCommand(arguments.subList(1, arguments.size()), Workplace.realPath(Path.of(""))).run();
    }

    private int run() throws InterruptedException {
        Runtime.getRuntime().addShutdownHook(new Thread(this::stop, "mvn-truce-stop"));
        Optional<AdmittedBuild> build = Optional.empty();
        Optional<MemoryLimit> limit = Optional.empty();
        try {
            Path root = root(directory);
            Optional<Truce> truce = Truce.open(new Properties(), root, ERRORS);
            if (truce.isPresent()) {
                build = Optional.of(truce.get().enter(work(command, directory, root)));
                limit = truce.get().limit();
            }
        } catch (Truce.NotStartedException e) {
            ERRORS.warn(e.getMessage());
            return REFUSED;
        } catch (IOException | RuntimeException e) {
            ERRORS.warn(Messages.off(e));
        }
        build.ifPresent(AdmittedBuild::measure);
        int exitCode = execute(build, limit);
        if (build.isPresent() && !child.stopped()) {
            end(build.get(), exitCode);
        }
        return exitCode;
    }

    private int execute(Optional<AdmittedBuild> build, Optional<MemoryLimit> limit) throws InterruptedException {
        try {
            child.start(limit.map(group -> group.around(command)).orElse(command));
        } catch (IOException e) {
            ERRORS.warn(Messages.PREFIX + "The command " + name(command) + " could not be started.");
            return NOT_FOUND;
        }
        Optional<KillWatch> watch = Optional.empty();
        while (!child.ended(POLL_MILLIS)) {
            if (watch.isEmpty() && limit.isPresent()) {
                watch = limit.get().watch(child.pid());
                Optional<KillWatch> found = watch;
                build.ifPresent(admitted -> admitted.watch(found));
            }
            watch.ifPresent(KillWatch::kills);
        }
        return child.exitCode();
    }

    private static void end(AdmittedBuild build, int exitCode) {
        try {
            build.end(
                    exitCode != 0,
                    recording -> Optional.of(recording.lowestAvailable())
                            .filter(lowest -> exitCode == KILLED)
                            .map(Messages::killedForUnknownReason));
        } catch (IOException | RuntimeException e) {
            ERRORS.warn(Messages.PREFIX + "There is no report after a problem: " + e);
        }
    }

    /** Runs when this process ends for any reason, also after a signal. */
    private void stop() {
        child.stop();
        try {
            Truce.leave();
        } catch (IOException | RuntimeException e) {
            ERRORS.warn(Messages.PREFIX + "The queue file of this command could not be deleted: " + e);
        }
    }

    /** Commands get no turns for a directory, since nobody can tell where they write. */
    static Truce.Work work(List<String> command, Path directory, Path root) {
        Optional<GitRepository> git = GitRepository.around(directory);
        String place = git.map(GitRepository::common).orElse(root).toString();
        String relative = git.map(GitRepository::top).orElse(root).relativize(directory).toString();
        BuildKind kind = new BuildKind(
                place + ":" + name(command), "directory=" + relative + " command=" + fingerprint(command), false);
        return new Truce.Work(kind, name(command), Workplace.of(root), Set.of(), false);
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
        Path name = Path.of(command.get(0)).getFileName();
        return name == null ? "command" : name.toString();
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
        public void warn(String message) {
            System.err.println(message);
        }

        @Override
        public void info(String message) {
            System.err.println(message);
        }
    }
}

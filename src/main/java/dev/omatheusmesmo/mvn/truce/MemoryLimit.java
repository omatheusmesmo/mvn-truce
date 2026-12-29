package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Moves builds into control groups through the systemd of the user. Each build gets a group of its own inside one that
 * all builds share, and the shared one has the limit. When the builds together grow beyond it, the kernel ends one of
 * their processes and leaves the terminal and the agent alone.
 *
 * <p>The limit is shared because a JVM takes its default heap from the smallest limit above it. A limit made for one
 * build would shrink the heap of the test JVMs in it.
 */
final class MemoryLimit {

    /**
     * Megabytes. A build that compiles one class survives with 128 and not with 80, and below that Maven itself is ended
     * before it can say why.
     */
    static final long SMALLEST = 256;

    private static final long BYTES_PER_MEGABYTE = 1024L * 1024;
    private static final long COMMAND_SECONDS = 2;
    private static final int MOVE_ATTEMPTS = 50;
    private static final long MOVE_PAUSE_MILLIS = 10;

    private static final String MOVE_SCRIPT = """
            if %s </dev/null >/dev/null 2>&1; then
              mvn_truce_attempt=0
              while [ "$mvn_truce_attempt" -lt %d ]; do
                read -r mvn_truce_group </proc/$$/cgroup
                case $mvn_truce_group in */%s) break ;; esac
                mvn_truce_attempt=$((mvn_truce_attempt + 1))
                sleep 0.01
              done
            fi
            exec "$@"
            """;

    private final LinuxMemory memory;
    private final String slice;
    private final long shared;
    private final OptionalLong own;

    /**
     * @param shared megabytes for all builds together
     * @param own    megabytes for this build alone, on top of the shared limit
     */
    MemoryLimit(LinuxMemory memory, String group, long shared, OptionalLong own) {
        this.memory = memory;
        this.slice = slice(group);
        this.shared = shared;
        this.own = own;
    }

    /**
     * Sets the shared limit. Returns false when there can be no group: without systemd, when this process is already
     * inside a limited group, since leaving it would remove a limit that somebody chose, or in a sandbox, where systemd
     * would take a process id for the one of an unrelated process outside.
     */
    boolean prepare() throws InterruptedException {
        return !memory.limited()
                && !ProcessTable.sandboxed()
                && succeeds(call("SetUnitProperties", "sba(sv)", slice, "true", "1", "MemoryMax", "t", bytes(shared)));
    }

    /** Moves the running process, with everything it starts from now on. Empty when that did not work. */
    Optional<KillWatch> join(long pid) throws InterruptedException {
        if (!succeeds(startScope(Long.toString(pid)))) {
            return Optional.empty();
        }
        for (int attempt = 0; attempt < MOVE_ATTEMPTS; attempt++) {
            Optional<KillWatch> watch = watch(pid);
            if (watch.isPresent()) {
                return watch;
            }
            Thread.sleep(MOVE_PAUSE_MILLIS);
        }
        return Optional.empty();
    }

    /**
     * Returns a command that moves itself into its group before it runs the given one with the same process id. It runs
     * the given command in any case. The arguments stay out of the script, so the shell never reads them.
     */
    List<String> around(List<String> command) {
        String call = startScope("$$").stream().map(word -> '"' + word + '"').collect(Collectors.joining(" "));
        String script = MOVE_SCRIPT.formatted(call, MOVE_ATTEMPTS, scope("$$"));
        List<String> result = new ArrayList<>(List.of("sh", "-c", script, "mvn-truce"));
        result.addAll(command);
        return result;
    }

    /** Empty while the process is not in the group made for it. */
    Optional<KillWatch> watch(long pid) {
        return memory.controlGroup(pid)
                .filter(group -> group.endsWith(scope(Long.toString(pid))))
                .map(group -> new KillWatch(memory, group, shared, own));
    }

    private List<String> startScope(String pid) {
        List<String> properties = new ArrayList<>(List.of(
                "PIDs", "au", "1", pid,
                "Slice", "s", slice,
                "OOMPolicy", "s", "continue",
                "CollectMode", "s", "inactive-or-failed"));
        own.ifPresent(limit -> properties.addAll(List.of(
                "MemoryMax", "t", bytes(limit),
                "MemorySwapMax", "t", "0")));
        List<String> arguments = new ArrayList<>(List.of(scope(pid), "fail", own.isPresent() ? "6" : "4"));
        arguments.addAll(properties);
        arguments.add("0");
        return call("StartTransientUnit", "ssa(sv)a(sa(sv))", arguments.toArray(String[]::new));
    }

    static String slice(String group) {
        return "app-" + group + ".slice";
    }

    private static String scope(String pid) {
        return "mvn-truce-" + pid + ".scope";
    }

    private static String bytes(long megabytes) {
        return Long.toString(megabytes * BYTES_PER_MEGABYTE);
    }

    private static List<String> call(String method, String signature, String... arguments) {
        List<String> call = new ArrayList<>(List.of(
                "busctl", "--user", "--quiet", "--timeout=" + COMMAND_SECONDS, "call",
                "org.freedesktop.systemd1", "/org/freedesktop/systemd1", "org.freedesktop.systemd1.Manager",
                method, signature));
        call.addAll(List.of(arguments));
        return call;
    }

    private static boolean succeeds(List<String> call) throws InterruptedException {
        try {
            Process process = new ProcessBuilder(call)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            if (process.waitFor(COMMAND_SECONDS, TimeUnit.SECONDS)) {
                return process.exitValue() == 0;
            }
            process.destroyForcibly();
            return false;
        } catch (IOException e) {
            return false;
        }
    }
}

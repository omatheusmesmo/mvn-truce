package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.TimeUnit;

/**
 * Moves the running build into a control group of its own, through the systemd of the user. When the build grows beyond
 * the limit, the kernel ends one of its processes and leaves the terminal, the agent and the other builds alone.
 */
final class MemoryLimit {

    private static final long BYTES_PER_MEGABYTE = 1024L * 1024;
    private static final long COMMAND_SECONDS = 2;
    private static final int MOVE_ATTEMPTS = 50;
    private static final long MOVE_PAUSE_MILLIS = 10;

    private final LinuxMemory memory;
    private final String command;

    MemoryLimit(LinuxMemory memory) {
        this(memory, "busctl");
    }

    MemoryLimit(LinuxMemory memory, String command) {
        this.memory = memory;
        this.command = command;
    }

    /**
     * Returns the limit that is in force, or empty when systemd is not available. A build that is already inside a
     * limited group stays there, since leaving it would remove a limit that somebody chose.
     */
    OptionalLong apply(long pid, long megabytes) throws InterruptedException {
        if (memory.limited()) {
            return OptionalLong.empty();
        }
        String group = "mvn-truce-" + pid + ".scope";
        List<String> call = List.of(
                command, "--user", "--quiet", "call",
                "org.freedesktop.systemd1", "/org/freedesktop/systemd1", "org.freedesktop.systemd1.Manager",
                "StartTransientUnit", "ssa(sv)a(sa(sv))", group, "fail",
                "4",
                "PIDs", "au", "1", Long.toString(pid),
                "MemoryMax", "t", Long.toString(megabytes * BYTES_PER_MEGABYTE),
                "MemorySwapMax", "t", "0",
                "OOMPolicy", "s", "continue",
                "0");
        try {
            Process process = new ProcessBuilder(call)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            if (!process.waitFor(COMMAND_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return OptionalLong.empty();
            }
        } catch (IOException e) {
            return OptionalLong.empty();
        }
        for (int attempt = 0; attempt < MOVE_ATTEMPTS; attempt++) {
            Optional<String> current = memory.ownGroupName();
            if (current.filter(group::equals).isPresent()) {
                return OptionalLong.of(megabytes);
            }
            Thread.sleep(MOVE_PAUSE_MILLIS);
        }
        return OptionalLong.empty();
    }
}

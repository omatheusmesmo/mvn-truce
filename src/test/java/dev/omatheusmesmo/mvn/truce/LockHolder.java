package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Keeps the lock of the queue in a process of its own. The kernel gives the locks of a process back as soon as it closes
 * the file anywhere, so the process that runs the tests cannot do it.
 */
final class LockHolder implements AutoCloseable {

    private final Path file;
    private Process process;

    LockHolder(Path home) {
        this.file = home.resolve("builds/decisions.lock");
    }

    void take() {
        try {
            Files.createDirectories(file.getParent());
            process = new ProcessBuilder(
                            Path.of(System.getProperty("java.home"), "bin/java").toString(),
                            "-cp",
                            Path.of(LockHolder.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                                    .toString(),
                            LockHolder.class.getName(),
                            file.toString())
                    .start();
            if (process.getInputStream().read() < 0) {
                throw new IllegalStateException("The lock was not free");
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    ProcessHandle process() {
        return process.toHandle();
    }

    @Override
    public void close() {
        if (process != null) {
            process.destroyForcibly().onExit().join();
        }
    }

    public static void main(String[] arguments) throws IOException {
        try (FileChannel channel =
                FileChannel.open(Path.of(arguments[0]), StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            channel.lock();
            System.out.println("locked");
            System.in.read();
        }
    }
}

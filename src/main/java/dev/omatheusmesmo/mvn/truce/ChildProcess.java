package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/** A command that uses the terminal of this process and must not outlive it. */
final class ChildProcess {

    private static final Duration TIME_TO_END = Duration.ofSeconds(5);
    private static final long POLL_MILLIS = 50;
    private static final int NEVER_STARTED = 143;

    private Process process;
    private boolean stopped;

    /** Does nothing once this process is about to end. */
    synchronized void start(List<String> command) throws IOException {
        if (!stopped) {
            process = new ProcessBuilder(command).inheritIO().start();
        }
    }

    /** Whether this process ended the command, because it was told to end itself. */
    synchronized boolean stopped() {
        return stopped;
    }

    /** Waits up to the given time for the command to end. */
    boolean ended(long millis) throws InterruptedException {
        Process current = current();
        return current == null || current.waitFor(millis, TimeUnit.MILLISECONDS);
    }

    long pid() {
        return current().pid();
    }

    /** For a command that a signal ended, 128 and the number of the signal. */
    int exitCode() {
        Process current = current();
        return current == null ? NEVER_STARTED : current.exitValue();
    }

    /** Asks the command and everything it started to end, and ends what is left after a few seconds. */
    void stop() {
        Process current = markStopped();
        if (current == null || !current.isAlive()) {
            return;
        }
        List<ProcessHandle> processes = withDescendants(current.toHandle()).toList();
        processes.forEach(ProcessHandle::destroy);
        long deadline = System.nanoTime() + TIME_TO_END.toNanos();
        while (processes.stream().anyMatch(ProcessHandle::isAlive) && System.nanoTime() < deadline) {
            try {
                Thread.sleep(POLL_MILLIS);
            } catch (InterruptedException e) {
                break;
            }
        }
        processes.stream().flatMap(ChildProcess::withDescendants).forEach(ProcessHandle::destroyForcibly);
    }

    private static Stream<ProcessHandle> withDescendants(ProcessHandle process) {
        return Stream.concat(process.descendants(), Stream.of(process));
    }

    private synchronized Process current() {
        return process;
    }

    private synchronized Process markStopped() {
        stopped = true;
        return process;
    }
}

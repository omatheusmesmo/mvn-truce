package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.OptionalInt;

/**
 * Makes the kernel end builds before the terminal, the agent and the desktop when the whole computer has no memory
 * left.
 *
 * <p>The kernel ends the process with the highest score: its share of all memory and swap in thousandths, plus this
 * value. Processes inherit the value from the one that starts them, so it reaches the test JVMs too. No right is needed
 * to raise it.
 */
final class OutOfMemoryOrder {

    /**
     * Applications in a systemd session have 200, and browsers give 300 to the tabs they can lose first. With 500 a
     * small build goes before any application that uses less than a fifth of the memory. It is far from 1000, with
     * which a build would always go first, also when a program that runs wild has taken nearly everything.
     */
    private static final int BUILDS = 500;

    private final Path file;

    OutOfMemoryOrder() {
        this(Path.of("/proc/self/oom_score_adj"));
    }

    OutOfMemoryOrder(Path file) {
        this.file = file;
    }

    /**
     * Applies to this process and to what it starts from now on. Returns the value from before when it was lower, and
     * nothing when there was nothing to do or the system does not allow it.
     */
    OptionalInt raise() {
        try {
            int before = Integer.parseInt(Files.readString(file).trim());
            if (before < BUILDS) {
                write(BUILDS);
                return OptionalInt.of(before);
            }
        } catch (IOException | RuntimeException e) {
            return OptionalInt.empty();
        }
        return OptionalInt.empty();
    }

    /** What this process has already started keeps the higher value. */
    void restore(OptionalInt before) {
        if (before.isPresent()) {
            try {
                write(before.getAsInt());
            } catch (IOException | RuntimeException e) {
                return;
            }
        }
    }

    private void write(int value) throws IOException {
        Files.writeString(
                file, Integer.toString(value), StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
    }
}

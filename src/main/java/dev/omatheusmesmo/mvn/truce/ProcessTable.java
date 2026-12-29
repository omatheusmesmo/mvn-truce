package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.stream.Stream;

/** Tells processes apart with what the kernel reports in {@code /proc}. */
final class ProcessTable {

    private static final Path PROC = Path.of("/proc");
    private static final String OUTSIDE_ANY_SANDBOX = "4026531836";
    private static final int STATE = 0;
    private static final int PARENT = 1;
    private static final int START_TIME = 19;
    private static final int LOCK_TYPE = 1;
    private static final int LOCK_PID = 4;
    private static final int LOCK_NODE = 5;

    private ProcessTable() {
    }

    /**
     * When the process started, in ticks since the computer did. A time of day would change after a suspend or when the
     * clock is set. Empty for a process that has ended.
     */
    static OptionalLong start(long pid) {
        return fields(PROC.resolve(Long.toString(pid)))
                .map(fields -> number(fields, START_TIME))
                .orElse(OptionalLong.empty());
    }

    static OptionalLong start(String stat) {
        return number(fields(stat), START_TIME);
    }

    /** @param process its directory in {@code /proc} */
    static OptionalLong parent(Path process) {
        return fields(process).map(fields -> number(fields, PARENT)).orElse(OptionalLong.empty());
    }

    /** Whether somebody stopped the process, for example with Ctrl-Z, and it can continue later. */
    static boolean suspended(long pid) {
        return fields(PROC.resolve(Long.toString(pid))).filter(fields -> fields[STATE].equals("T")).isPresent();
    }

    private static Optional<String[]> fields(Path process) {
        try {
            return Optional.of(fields(Files.readString(process.resolve("stat"), StandardCharsets.ISO_8859_1)));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    /** What follows the name of the program, which can contain spaces, parentheses and any other byte. */
    private static String[] fields(String stat) {
        return stat.substring(stat.lastIndexOf(')') + 1).trim().split(" ");
    }

    /** Empty for a process that has ended. */
    private static OptionalLong number(String[] fields, int index) {
        boolean ended = fields.length <= START_TIME || fields[STATE].equals("Z") || fields[STATE].equals("X");
        return ended ? OptionalLong.empty() : OptionalLong.of(Long.parseLong(fields[index]));
    }

    /** Empty when nobody has a lock on the file, or the one who has it is outside this namespace. */
    static OptionalLong lockHolder(Path file) {
        try {
            String node = ":" + Files.getAttribute(file, "unix:ino");
            Path real = file.toRealPath();
            return Files.readAllLines(PROC.resolve("locks")).stream()
                    .map(line -> line.trim().split("\\s+"))
                    .filter(fields -> fields.length > LOCK_NODE && fields[LOCK_TYPE].equals("POSIX"))
                    .filter(fields -> fields[LOCK_NODE].endsWith(node))
                    .mapToLong(fields -> Long.parseLong(fields[LOCK_PID]))
                    .filter(pid -> hasOpen(pid, real))
                    .findFirst();
        } catch (IOException | RuntimeException e) {
            return OptionalLong.empty();
        }
    }

    /** The number of a file is only unique in its file system. */
    private static boolean hasOpen(long pid, Path file) {
        try (Stream<Path> open = Files.list(PROC.resolve(pid + "/fd"))) {
            return open.anyMatch(descriptor -> leadsTo(descriptor, file));
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean leadsTo(Path descriptor, Path file) {
        try {
            return Files.readSymbolicLink(descriptor).equals(file);
        } catch (IOException e) {
            return false;
        }
    }

    /** The name that the kernel shows for a process, without the control characters it may contain. */
    static String name(long pid) {
        try {
            return Files.readString(PROC.resolve(pid + "/comm"), StandardCharsets.ISO_8859_1)
                    .trim()
                    .replaceAll("[^ -~]", "?");
        } catch (IOException e) {
            return "unknown";
        }
    }

    /** Processes with different namespaces do not see each other and can have the same id. */
    static String namespace() {
        try {
            return Files.readSymbolicLink(PROC.resolve("self/ns/pid")).toString().replaceAll("\\D", "");
        } catch (IOException | UnsupportedOperationException e) {
            return "0";
        }
    }

    /** Another one each time the computer starts. */
    static String boot() {
        try {
            return Files.readString(PROC.resolve("sys/kernel/random/boot_id")).trim();
        } catch (IOException e) {
            return "";
        }
    }

    static boolean sandboxed() {
        return !namespace().equals(OUTSIDE_ANY_SANDBOX);
    }
}

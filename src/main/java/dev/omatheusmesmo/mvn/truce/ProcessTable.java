package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.OptionalLong;

/** Tells processes apart with what the kernel reports in {@code /proc}. */
final class ProcessTable {

    private static final Path PROC = Path.of("/proc");
    private static final String OUTSIDE_ANY_SANDBOX = "4026531836";
    private static final int STATE = 0;
    private static final int START_TIME = 19;

    private ProcessTable() {
    }

    /**
     * When the process started, in ticks since the computer did. A time of day would change after a suspend or when the
     * clock is set. Empty for a process that has ended.
     */
    static OptionalLong start(long pid) {
        try {
            return start(Files.readString(PROC.resolve(pid + "/stat"), StandardCharsets.ISO_8859_1));
        } catch (IOException e) {
            return OptionalLong.empty();
        }
    }

    /** The second field is the name of the program, which can contain spaces, parentheses and any other byte. */
    static OptionalLong start(String stat) {
        String[] fields = stat.substring(stat.lastIndexOf(')') + 1).trim().split(" ");
        boolean ended = fields.length <= START_TIME || fields[STATE].equals("Z") || fields[STATE].equals("X");
        return ended ? OptionalLong.empty() : OptionalLong.of(Long.parseLong(fields[START_TIME]));
    }

    /** Processes with different namespaces do not see each other and can have the same id. */
    static String namespace() {
        try {
            return Files.readSymbolicLink(PROC.resolve("self/ns/pid")).toString().replaceAll("\\D", "");
        } catch (IOException | UnsupportedOperationException e) {
            return "0";
        }
    }

    static boolean sandboxed() {
        return !namespace().equals(OUTSIDE_ANY_SANDBOX);
    }
}

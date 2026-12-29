package dev.omatheusmesmo.mvn.truce;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/** Tells a computer without memory from a JVM with a limit that is too small, since the remedies are opposite. */
final class FailureAdvice {

    private static final Pattern JVM_LIMIT = Pattern.compile(
            "OutOfMemoryError: (Java heap space|GC overhead limit exceeded|Metaspace|Compressed class space)");
    private static final Pattern KILLED = Pattern.compile("(?i)exit(ed with)? code:? 137\\b");
    private static final Pattern REFUSED =
            Pattern.compile("Cannot allocate memory|insufficient memory for the Java Runtime|errno=12\\b");

    private FailureAdvice() {
    }

    static Optional<Advice> of(List<Throwable> failures, long lowestAvailable) {
        StringBuilder text = new StringBuilder();
        Set<Throwable> seen = new HashSet<>();
        failures.forEach(failure -> collect(failure, seen, text));

        var limit = JVM_LIMIT.matcher(text);
        if (limit.find()) {
            return Optional.of(new Advice("A JVM of this build reached its own limit (" + limit.group(1)
                    + "). This is not the memory of the computer: freeing memory or trying again does not help. "
                    + "Its limit has to be raised, or it has to do less work, for example fewer test classes per JVM.",
                    false));
        }
        if (KILLED.matcher(text).find()) {
            return Optional.of(new Advice("A process of this build was killed (exit code 137). It is not a test "
                    + "failure. The usual cause is a computer or container without memory; the lowest available memory "
                    + "seen during this build was " + Megabytes.format(lowestAvailable) + ".", true));
        }
        if (REFUSED.matcher(text).find()) {
            return Optional.of(new Advice("The computer had no memory left for a process of this build. It is not a "
                    + "test failure. The lowest available memory seen during this build was "
                    + Megabytes.format(lowestAvailable) + ".", true));
        }
        return Optional.empty();
    }

    /** @param outOfMemory whether more free memory would have helped */
    record Advice(String text, boolean outOfMemory) {
    }

    private static void collect(Throwable failure, Set<Throwable> seen, StringBuilder text) {
        if (failure == null || !seen.add(failure)) {
            return;
        }
        text.append(failure).append('\n');
        collect(failure.getCause(), seen, text);
        for (Throwable suppressed : failure.getSuppressed()) {
            collect(suppressed, seen, text);
        }
    }
}

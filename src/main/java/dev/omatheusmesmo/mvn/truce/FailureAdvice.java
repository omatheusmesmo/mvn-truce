package dev.omatheusmesmo.mvn.truce;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/** Tells a computer without memory from a JVM with a limit that is too small, since the remedies are opposite. */
final class FailureAdvice {

    private static final Pattern JVM_LIMIT =
            Pattern.compile("OutOfMemoryError: (Java heap space|GC overhead limit exceeded|Metaspace|Compressed class space)");
    private static final Pattern KILLED = Pattern.compile("(?i)exit(ed with)? code:? 137\\b");

    private FailureAdvice() {
    }

    static Optional<String> of(List<Throwable> failures, long lowestAvailable) {
        StringBuilder text = new StringBuilder();
        Set<Throwable> seen = new HashSet<>();
        failures.forEach(failure -> collect(failure, seen, text));

        var limit = JVM_LIMIT.matcher(text);
        if (limit.find()) {
            return Optional.of("A JVM of this build reached its own limit (" + limit.group(1)
                    + "). This is not the memory of the computer: freeing memory or trying again does not help. "
                    + "Its limit has to be raised, or it has to do less work, for example fewer test classes per JVM.");
        }
        if (KILLED.matcher(text).find()) {
            return Optional.of("A process of this build was killed (exit code 137). It is not a test failure. "
                    + "The usual cause is a computer or container without memory; the lowest available memory seen "
                    + "during this build was " + Megabytes.format(lowestAvailable) + ".");
        }
        return Optional.empty();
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

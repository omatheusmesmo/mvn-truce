package dev.omatheusmesmo.mvn.truce;

import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;

/**
 * What people and agents read. Agents also get the facts as {@code key=value} pairs. The texts state what happens and
 * give no orders, so a cautious agent can still use them.
 */
final class Messages {

    static final String PREFIX = "[mvn-truce] ";
    private static final int LISTED_STEPS = 5;

    private final boolean agent;
    private final Duration maxWait;
    private final TimeoutAction onTimeout;

    Messages(boolean agent, TruceConfig config) {
        this.agent = agent;
        this.maxWait = config.maxWait();
        this.onTimeout = config.onTimeout();
    }

    String waiting(Gate.Waiting waiting) {
        boolean first = waiting.waited().compareTo(Duration.ofSeconds(1)) < 0;
        String text = first
                ? "Queued and not started yet: " + reason(waiting) + ". " + end(waiting.decision())
                : "Still queued after " + format(waiting.waited()) + ": " + reason(waiting) + "."
                        + (waitsForDirectory(waiting.decision()) ? " " + end(waiting.decision()) : "");
        return PREFIX + text + facts("state=queued reason=" + reasonName(waiting.decision())
                + " need_mb=" + waiting.ticket().estimate()
                + " free_mb=" + Math.max(0, waiting.decision().free())
                + " waited_s=" + waiting.waited().toSeconds());
    }

    String timedOut(Gate.Passage passage) {
        if (onTimeout == TimeoutAction.RUN) {
            return PREFIX + "Starting after waiting " + format(passage.waited())
                    + ", although there is still no room for this build." + facts("state=started_without_room");
        }
        return PREFIX + "Not started after waiting " + format(passage.waited())
                + ". Nothing ran, so this is not a failure of the code." + facts("state=not_started");
    }

    /** Ends what a waiting message began, since a quiet build shows nothing else before it is done. */
    String started(Gate.Passage passage) {
        return PREFIX + "Started after waiting " + format(passage.waited()) + "."
                + facts("state=running waited_s=" + passage.waited().toSeconds());
    }

    String tooLarge(Ticket ticket) {
        return PREFIX + "Starting although there is no room: this build is expected to use "
                + Megabytes.format(ticket.estimate())
                + ", more than this computer has after the reserve." + facts("state=started_without_room");
    }

    String killed(KillWatch.Kills kills) {
        String killed = PREFIX + "The kernel ended " + (kills.count() == 1 ? "a process" : kills.count() + " processes")
                + " of this build, ";
        return switch (kills.reason()) {
            case OWN_LIMIT -> killed + "which reached its memory limit of " + Megabytes.format(kills.limit())
                    + ", set with truce.limit. This is not a test failure."
                    + facts("state=reached_limit limit_mb=" + kills.limit() + " scope=build");
            case SHARED_LIMIT -> killed + "because the builds together reached their memory limit of "
                    + Megabytes.format(kills.limit()) + ". This is not a test failure, and another build may have used most of it."
                    + facts("state=reached_limit limit_mb=" + kills.limit() + " scope=shared");
            case COMPUTER -> killed + "because the computer had no memory left. This is not a test failure."
                    + facts("state=out_of_memory");
        };
    }

    String sandboxed() {
        return PREFIX + "This build runs in a sandbox or container, so it and the builds outside cannot see each other."
                + " They do not wait for each other, and this build has no memory limit from mvn-truce."
                + facts("state=sandboxed");
    }

    static String off(Throwable problem) {
        return PREFIX + "Off for this build after a problem, so it does not wait and is not in the queue: " + problem;
    }

    /** For a command whose group was gone before the reason could be read. */
    static String killedForUnknownReason(long lowestAvailable) {
        return "The command was killed (exit code 137). If nobody stopped it, the kernel did, because the command reached"
                + " a memory limit or the computer had no memory left. The lowest available memory seen while it ran was "
                + Megabytes.format(lowestAvailable) + ".";
    }

    String finished(MemoryRecorder.Recording recording, Duration waited) {
        StringBuilder text = new StringBuilder(PREFIX)
                .append("Peak memory ")
                .append(Megabytes.format(recording.peak()));
        if (!recording.highestSteps().isEmpty()) {
            text.append(", highest during ").append(recording.highestSteps());
        }
        if (waited.compareTo(Duration.ofSeconds(1)) >= 0) {
            text.append(", after waiting ").append(format(waited)).append(" to start");
        }
        return text.append('.').toString();
    }

    List<String> steps(MemoryRecorder.Recording recording) {
        return recording.steps().stream()
                .limit(LISTED_STEPS)
                .map(step -> PREFIX + "  " + Megabytes.format(step.megabytes()) + "  " + step.step())
                .toList();
    }

    private static String reason(Gate.Waiting waiting) {
        String running = waiting.running().isEmpty()
                ? "other programs use the memory"
                : "running now: "
                        + waiting.running().stream().map(Ticket::label).collect(Collectors.joining(", "));
        return switch (waiting.decision().outcome()) {
            case WAIT_FOR_DIRECTORY -> "another build writes to the same directory, " + running;
            case WAIT_FOR_TURN -> "builds ahead in the queue go first, " + running;
            default -> "it needs " + Megabytes.format(waiting.ticket().estimate()) + " and "
                    + Megabytes.format(waiting.decision().free()) + " is free, " + running;
        };
    }

    private static String reasonName(Decision decision) {
        return switch (decision.outcome()) {
            case WAIT_FOR_DIRECTORY -> "directory";
            case WAIT_FOR_TURN -> "turn";
            default -> "memory";
        };
    }

    private String end(Decision decision) {
        String start = "It starts on its own when "
                + (waitsForDirectory(decision) ? "that build ends" : "there is room");
        if (onTimeout == TimeoutAction.FAIL) {
            return start + ", or gives up after waiting " + format(maxWait) + ".";
        }
        return waitsForDirectory(decision)
                ? start + "."
                : start + ". After " + format(maxWait) + " it starts even without room, one build per minute.";
    }

    private static boolean waitsForDirectory(Decision decision) {
        return decision.outcome() == Decision.Outcome.WAIT_FOR_DIRECTORY;
    }

    private String facts(String facts) {
        return agent ? " " + facts : "";
    }

    static String format(Duration duration) {
        long seconds = Math.max(0, duration.toSeconds());
        if (seconds < 60) {
            return seconds + " s";
        }
        return seconds % 60 == 0 ? seconds / 60 + " min" : seconds / 60 + " min " + seconds % 60 + " s";
    }
}

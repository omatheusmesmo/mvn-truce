package dev.omatheusmesmo.mvn.truce;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * What people and agents read. Agents also get the facts as {@code key=value} pairs. The texts state what happens and
 * give no orders, so a cautious agent can still use them.
 */
final class Messages {

    static final String USAGE = """
            Usage: java -jar mvn-truce.jar [--json]
                   java -jar mvn-truce.jar run -- <command> [arguments]
                   java -jar mvn-truce.jar stats [--days <1 to 60>] [--project <name>] [--json]
                   java -jar mvn-truce.jar forget [--project <name>]

            Without arguments it shows the memory of the computer and the builds in the queue, with --json as JSON.
            run waits until there is room for the command, and then runs it.
            stats sums up the builds of the last 7 days, or of as many as given: how many waited, how they ended and how
            many ran together. A project is the artifactId here.
            forget deletes what is known about the memory of earlier builds: of all projects, or of the ones with this
            artifactId or groupId:artifactId.
            """;

    static final String PREFIX = "[mvn-truce] ";
    private static final int LISTED_STEPS = 5;

    /** Agents run a command with a time limit, and give up on a build that is only waiting. */
    private static final String PLACE = " A time limit of this command counts the wait too. If the command is stopped"
            + " before the build starts, the same command keeps this place and the time waited for "
            + format(TicketStore.PLACE_KEPT) + ".";

    private final boolean agent;
    private final Duration maxWait;
    private final TimeoutAction onTimeout;

    Messages(boolean agent, TruceConfig config) {
        this.agent = agent;
        this.maxWait = config.maxWait();
        this.onTimeout = config.onTimeout();
    }

    String waiting(Gate.Waiting waiting) {
        String text = waiting.first()
                ? "Queued and not started yet: " + reason(waiting) + ". " + end(waiting.decision())
                : "Still queued after " + format(waiting.waited()) + ": " + reason(waiting) + "."
                        + (waitsForDirectory(waiting.decision()) ? " " + end(waiting.decision()) : "");
        String holders = waitsForDirectory(waiting.decision()) && !waiting.running().isEmpty()
                ? " holder_pid="
                        + waiting.running().stream()
                                .map(ticket -> Long.toString(ticket.pid()))
                                .collect(Collectors.joining(","))
                : "";
        return PREFIX + text + (agent && waiting.first() && !waiting.ticket().inside() ? PLACE : "")
                + facts("state=queued reason=" + waiting.decision().reason() + holders
                + " need_mb=" + waiting.ticket().estimate()
                + " free_mb=" + Math.max(0, waiting.decision().free())
                + " reserve_mb=" + waiting.decision().reserve()
                + " waited_s=" + waiting.waited().toSeconds());
    }

    String returned(Duration waitedBefore) {
        return PREFIX + "This build is back in the place in the queue that it had before it was stopped, with the "
                + format(waitedBefore) + " it had waited." + facts("place=kept waited_s=" + waitedBefore.toSeconds());
    }

    String timedOut(Gate.Passage passage) {
        if (onTimeout == TimeoutAction.RUN && passage.lockHolder().isPresent()) {
            return withoutQueue(passage);
        }
        if (onTimeout == TimeoutAction.RUN) {
            return PREFIX + "Starting after waiting " + format(passage.waited())
                    + ", although there is still no room for this build." + facts("state=started_without_room");
        }
        return PREFIX + "Not started after waiting " + format(passage.waited())
                + ". Nothing ran, so this is not a failure of the code." + facts("state=not_started");
    }

    String withoutQueue(Gate.Passage passage) {
        return PREFIX + "Starting without the queue after waiting " + format(passage.waited()) + ", because "
                + passage.lockHolder().orElse("another process holds its lock")
                + ". No other build known to it writes to the same directory."
                + facts("state=started_without_queue");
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
        Function<Ticket, String> description =
                waitsForDirectory(waiting.decision()) ? Messages::describe : Ticket::label;
        String running = waiting.running().isEmpty()
                ? ""
                : ", running now: "
                        + waiting.running().stream().map(description).collect(Collectors.joining(", "));
        return switch (waiting.decision().outcome()) {
            case WAIT_FOR_DIRECTORY -> "another build writes to the same directory" + running;
            case WAIT_FOR_TURN -> "builds ahead in the queue go first" + running;
            case WAIT_FOR_LOCK -> "the queue cannot decide, because "
                    + waiting.lockHolder().orElse("another process holds its lock");
            default -> memory(waiting.ticket().estimate(), waiting.decision())
                    + (running.isEmpty() ? elsewhere(waiting) : running);
        };
    }

    /** Enough to look at the build that holds the directory, or to stop it. */
    private static String describe(Ticket running) {
        return running.label() + " with pid " + running.pid()
                + running.startedAt()
                        .map(start -> " for " + format(Duration.between(start, Instant.now())))
                        .orElse("");
    }

    private static String memory(long needed, Decision decision) {
        String reserve = decision.reserve() > 0
                ? " besides the " + Megabytes.format(decision.reserve()) + " kept in reserve"
                : "";
        return "it needs " + Megabytes.format(needed) + " and " + Megabytes.format(decision.free()) + " is free" + reserve;
    }

    /** Other programs are not the reason when the build would fit without the reserve. */
    private static String elsewhere(Gate.Waiting waiting) {
        Decision decision = waiting.decision();
        return decision.free() + decision.reserve() < waiting.ticket().estimate() ? ", other programs use the rest" : "";
    }

    private String end(Decision decision) {
        String start = "It starts on its own when "
                + switch (decision.outcome()) {
                    case WAIT_FOR_DIRECTORY -> "that build ends";
                    case WAIT_FOR_LOCK -> "the queue can decide again and there is room";
                    default -> "there is room";
                };
        if (onTimeout == TimeoutAction.FAIL) {
            return start + ", or gives up after waiting " + format(maxWait) + ".";
        }
        return waitsForDirectory(decision) ? start + "." : start + ". " + withoutRoom();
    }

    private String withoutRoom() {
        Duration alone = AdmissionPolicy.WAIT_FOR_OTHER_PROGRAMS;
        return alone.compareTo(maxWait) < 0
                ? "It may use part of the reserve after " + format(alone) + " if no other build runs, or else after "
                        + format(maxWait) + ". From then on it starts anyway once no other build runs."
                : "After " + format(maxWait)
                        + " it may use part of the reserve, or starts anyway once no other build runs.";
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

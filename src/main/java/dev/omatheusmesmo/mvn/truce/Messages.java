package dev.omatheusmesmo.mvn.truce;

import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;

/**
 * What people and agents read. Agents also get the facts they cannot see: that a silent build is queued and not stuck,
 * and that nothing ran yet. The texts state facts and give no orders, so a cautious agent can still use them.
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
        StringBuilder text = new StringBuilder(PREFIX);
        if (waiting.waited().compareTo(Duration.ofSeconds(1)) >= 0) {
            text.append("Still waiting after ").append(format(waiting.waited())).append(". ");
        }
        text.append(waiting.decision().outcome() == Decision.Outcome.WAIT_FOR_TURN
                ? "Waiting for the builds ahead in the queue"
                : "Waiting for memory");
        text.append(": this build is expected to use ")
                .append(Megabytes.format(waiting.ticket().estimate()))
                .append(" and ")
                .append(Megabytes.format(waiting.decision().free()))
                .append(" is free for it.");
        if (!waiting.running().isEmpty()) {
            text.append(" Running now: ")
                    .append(waiting.running().stream().map(Ticket::label).collect(Collectors.joining(", ")))
                    .append('.');
        }
        if (agent) {
            text.append(" It is queued, not stuck, and no goal has run yet. It starts on its own when there is room")
                    .append(onTimeout == TimeoutAction.RUN ? ", or anyway after " : ", or fails after ")
                    .append(format(maxWait))
                    .append(". Stopping it loses its place, and a second build would only wait behind it.")
                    .append(" A tool with a shorter time limit needs to run it in the background.");
        }
        return text.toString();
    }

    String timedOut(Gate.Passage passage) {
        String reason = "no room after waiting " + format(passage.waited()) + ", with "
                + Megabytes.format(passage.decision().free()) + " free for this build";
        return PREFIX + (onTimeout == TimeoutAction.RUN
                ? "Starting anyway: " + reason + ". It may run out of memory."
                : "Not started: " + reason + ". No goal ran, so this says nothing about the code.");
    }

    String tooLarge(Ticket ticket) {
        return PREFIX + "Starting without waiting: this build is expected to use "
                + Megabytes.format(ticket.estimate())
                + ", more than this computer has after the reserve. It may run out of memory.";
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

    static String format(Duration duration) {
        long seconds = duration.toSeconds();
        if (seconds < 60) {
            return seconds + " s";
        }
        return seconds % 60 == 0 ? seconds / 60 + " min" : seconds / 60 + " min " + seconds % 60 + " s";
    }
}

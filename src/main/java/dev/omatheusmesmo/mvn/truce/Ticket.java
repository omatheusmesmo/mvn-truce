package dev.omatheusmesmo.mvn.truce;

import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.Comparator;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * One build known to the other builds of this user. The start of the process tells a build that is still alive from an
 * unrelated process that got the same id later.
 *
 * @param kind        what two builds have in common when one repeats the other
 * @param waited      how long the build had waited when this was written, also before it was stopped and started again
 * @param waitingFor  what a build in the queue waits for, in one word, for those who look at the queue
 * @param outputs     the directories of the modules that the build writes to
 * @param longRunning whether this is a development mode, which stays open for hours and mostly waits
 * @param seen        what was measured so far, for the build that finds this ticket when this one was killed
 * @param inside      whether another ticket already has the memory of this build, which then only needs its directories
 */
record Ticket(
        long pid,
        long processStart,
        String kind,
        Instant queuedAt,
        Duration waited,
        Optional<Instant> startedAt,
        Optional<String> waitingFor,
        long estimate,
        String project,
        String agent,
        Workplace workplace,
        Set<String> outputs,
        boolean longRunning,
        boolean inside,
        Seen seen) {

    private static final String SEPARATOR = "\n";

    /** Process ids start again with the computer, and with them the times since then. No process has this one. */
    private static final long BEFORE_THE_COMPUTER_STARTED = -1;

    static final Comparator<Ticket> ARRIVAL =
            Comparator.comparing(Ticket::queuedAt).thenComparing(Ticket::pid);

    /** People wait in front of the terminal, so their builds go before the ones of agents. */
    static final Comparator<Ticket> QUEUE = Comparator.comparing((Ticket ticket) -> !ticket.agent().isEmpty())
            .thenComparing(ARRIVAL);

    Ticket started(Instant time) {
        return with(pid, processStart, queuedAt, waited, Optional.of(time), Optional.empty());
    }

    Ticket waiting(String reason, Duration soFar) {
        return with(pid, processStart, queuedAt, soFar, startedAt, Optional.of(reason));
    }

    /** The same place in the queue for another process. */
    Ticket heldBy(long otherPid, long otherStart) {
        return with(otherPid, otherStart, queuedAt, waited, startedAt, waitingFor);
    }

    /** This build in the place of one that was stopped while it waited. */
    Ticket inPlaceOf(Ticket stopped) {
        return with(pid, processStart, stopped.queuedAt, stopped.waited, startedAt, waitingFor);
    }

    /** This build after the computer was started again, when another process can have the same id. */
    Ticket ofAnEarlierStart() {
        return with(pid, BEFORE_THE_COMPUTER_STARTED, queuedAt, waited, startedAt, waitingFor);
    }

    Ticket with(Seen measured) {
        return new Ticket(
                pid,
                processStart,
                kind,
                queuedAt,
                waited,
                startedAt,
                waitingFor,
                estimate,
                project,
                agent,
                workplace,
                outputs,
                longRunning,
                inside,
                measured);
    }

    private Ticket with(
            long newPid,
            long newProcessStart,
            Instant newQueuedAt,
            Duration newWaited,
            Optional<Instant> newStartedAt,
            Optional<String> newWaitingFor) {
        return new Ticket(
                newPid,
                newProcessStart,
                kind,
                newQueuedAt,
                newWaited,
                newStartedAt,
                newWaitingFor,
                estimate,
                project,
                agent,
                workplace,
                outputs,
                longRunning,
                inside,
                seen);
    }

    /** Whether this is the same build again, started in the same place. */
    boolean repeats(Ticket other) {
        return !kind.isEmpty()
                && inside == other.inside
                && kind.equals(other.kind)
                && workplace.directory().equals(other.workplace.directory())
                && outputs.equals(other.outputs);
    }

    /** Whether a build that is stopped now can come back to its place. */
    boolean waitsForItsTurn() {
        return !running() && !inside;
    }

    /** A command and the Maven inside it can be the same process, and each has a ticket. */
    String id() {
        return inside ? pid + "-inside" : Long.toString(pid);
    }

    boolean running() {
        return startedAt.isPresent();
    }

    /** False for a time in the future, which a corrected clock leaves behind. */
    boolean startedWithin(Duration period, Instant now) {
        return startedAt.map(time -> Duration.between(time, now))
                .filter(age -> !age.isNegative() && age.compareTo(period) < 0)
                .isPresent();
    }

    /** Whether this build has to wait because the other one writes to one of its directories. */
    boolean hasToWaitFor(Ticket other) {
        return other.running() && !other.longRunning && !Collections.disjoint(outputs, other.outputs);
    }

    boolean alive() {
        return ProcessTable.start(pid).equals(OptionalLong.of(processStart));
    }

    String label() {
        StringBuilder label = new StringBuilder(project);
        if (!workplace.name().isEmpty() && !workplace.name().equals(project)) {
            label.append(" in ").append(workplace.name());
        }
        if (!workplace.branch().isEmpty()) {
            label.append(" on ").append(workplace.branch());
        }
        if (!agent.isEmpty()) {
            label.append(" (").append(agent).append(')');
        }
        return inside ? label.append(" inside another build").toString() : label.toString();
    }

    Properties toProperties() {
        Properties properties = new Properties();
        properties.setProperty("pid", Long.toString(pid));
        properties.setProperty("process-start", Long.toString(processStart));
        properties.setProperty("kind", kind);
        properties.setProperty("queued-at", queuedAt.toString());
        properties.setProperty("waited", waited.toString());
        startedAt.ifPresent(time -> properties.setProperty("started-at", time.toString()));
        waitingFor.ifPresent(reason -> properties.setProperty("waiting-for", reason));
        properties.setProperty("estimate-mb", Long.toString(estimate));
        properties.setProperty("project", project);
        properties.setProperty("agent", agent);
        properties.setProperty("directory", workplace.directory());
        properties.setProperty("branch", workplace.branch());
        properties.setProperty("outputs", String.join(SEPARATOR, outputs));
        properties.setProperty("long-running", Boolean.toString(longRunning));
        properties.setProperty("inside", Boolean.toString(inside));
        properties.setProperty("peak-mb", Long.toString(seen.peak()));
        properties.setProperty("kernel-kills", Long.toString(seen.kernelKills()));
        return properties;
    }

    static Optional<Ticket> from(Properties properties) {
        try {
            return Optional.of(new Ticket(
                    Long.parseLong(properties.getProperty("pid")),
                    Long.parseLong(properties.getProperty("process-start")),
                    properties.getProperty("kind", ""),
                    Instant.parse(properties.getProperty("queued-at", "")),
                    Duration.parse(properties.getProperty("waited", "PT0S")),
                    Optional.ofNullable(properties.getProperty("started-at")).map(Instant::parse),
                    Optional.ofNullable(properties.getProperty("waiting-for")),
                    Math.max(0, Long.parseLong(properties.getProperty("estimate-mb"))),
                    properties.getProperty("project", "unknown"),
                    properties.getProperty("agent", ""),
                    new Workplace(properties.getProperty("directory", ""), properties.getProperty("branch", "")),
                    Stream.of(properties.getProperty("outputs", "").split(SEPARATOR))
                            .filter(output -> !output.isEmpty())
                            .collect(Collectors.toUnmodifiableSet()),
                    Boolean.parseBoolean(properties.getProperty("long-running")),
                    Boolean.parseBoolean(properties.getProperty("inside")),
                    new Seen(
                            Long.parseLong(properties.getProperty("peak-mb", "0")),
                            Long.parseLong(properties.getProperty("kernel-kills", "0")))));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    /**
     * @param peak        megabytes, or 0 while nothing is known
     * @param kernelKills how many processes the kernel had ended for lack of memory when the build started
     */
    record Seen(long peak, long kernelKills) {

        static final Seen NOTHING = new Seen(0, 0);
    }
}

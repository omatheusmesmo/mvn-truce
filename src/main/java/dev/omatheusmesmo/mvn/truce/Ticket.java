package dev.omatheusmesmo.mvn.truce;

import java.time.Instant;
import java.util.Comparator;
import java.util.Optional;
import java.util.Properties;

/**
 * One build known to the other builds of this user. The start time of the process tells a build that is still alive
 * from an unrelated process that got the same id later.
 *
 * @param writesOutput whether the build writes to the {@code target} directories for its whole duration, unlike a
 *                     development mode that stays open for hours
 */
record Ticket(
        long pid,
        long processStart,
        Instant queuedAt,
        State state,
        long estimate,
        String project,
        String agent,
        Workplace workplace,
        boolean writesOutput) {

    enum State {
        WAITING,
        RUNNING,
        /** Started without room after the longest wait. */
        FORCED
    }

    /** People wait in front of the terminal, so their builds go before the ones of agents. */
    static final Comparator<Ticket> QUEUE = Comparator.comparing((Ticket ticket) -> !ticket.agent().isEmpty())
            .thenComparing(Ticket::queuedAt)
            .thenComparing(Ticket::pid);

    Ticket in(State next) {
        return new Ticket(pid, processStart, queuedAt, next, estimate, project, agent, workplace, writesOutput);
    }

    boolean running() {
        return state != State.WAITING;
    }

    boolean sharesOutputWith(Ticket other) {
        return writesOutput && other.writesOutput && workplace.directory().equals(other.workplace.directory());
    }

    boolean alive() {
        return ProcessHandle.of(pid)
                .filter(ProcessHandle::isAlive)
                .filter(process -> processStart(process) == processStart)
                .isPresent();
    }

    String label() {
        StringBuilder label = new StringBuilder(project);
        if (!workplace.name().isEmpty() && !workplace.name().equals(project)) {
            label.append(" in ").append(workplace.name());
        }
        if (!workplace.branch().isEmpty()) {
            label.append(" on ").append(workplace.branch());
        }
        return agent.isEmpty() ? label.toString() : label.append(" (").append(agent).append(')').toString();
    }

    static long processStart(ProcessHandle process) {
        return process.info().startInstant().map(Instant::toEpochMilli).orElse(0L);
    }

    Properties toProperties() {
        Properties properties = new Properties();
        properties.setProperty("pid", Long.toString(pid));
        properties.setProperty("process-start", Long.toString(processStart));
        properties.setProperty("queued-at", queuedAt.toString());
        properties.setProperty("state", state.name());
        properties.setProperty("estimate-mb", Long.toString(estimate));
        properties.setProperty("project", project);
        properties.setProperty("agent", agent);
        properties.setProperty("directory", workplace.directory());
        properties.setProperty("branch", workplace.branch());
        properties.setProperty("writes-output", Boolean.toString(writesOutput));
        return properties;
    }

    static Optional<Ticket> from(Properties properties) {
        try {
            return Optional.of(new Ticket(
                    Long.parseLong(properties.getProperty("pid")),
                    Long.parseLong(properties.getProperty("process-start")),
                    Instant.parse(properties.getProperty("queued-at", "")),
                    State.valueOf(properties.getProperty("state")),
                    Long.parseLong(properties.getProperty("estimate-mb")),
                    properties.getProperty("project", "unknown"),
                    properties.getProperty("agent", ""),
                    new Workplace(properties.getProperty("directory", ""), properties.getProperty("branch", "")),
                    Boolean.parseBoolean(properties.getProperty("writes-output"))));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }
}

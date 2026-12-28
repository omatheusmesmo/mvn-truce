package dev.omatheusmesmo.mvn.truce;

import java.time.Instant;
import java.util.Comparator;
import java.util.Optional;
import java.util.Properties;

/**
 * One build known to the other builds of this user. The start time of the process tells a build that is still alive
 * from an unrelated process that got the same id later.
 */
record Ticket(
        long pid, long processStart, Instant queuedAt, boolean running, long estimate, String project, String agent) {

    /** People wait in front of the terminal, so their builds go before the ones of agents. */
    static final Comparator<Ticket> QUEUE = Comparator.comparing((Ticket ticket) -> !ticket.agent().isEmpty())
            .thenComparing(Ticket::queuedAt)
            .thenComparing(Ticket::pid);

    Ticket admitted() {
        return new Ticket(pid, processStart, queuedAt, true, estimate, project, agent);
    }

    boolean alive() {
        return ProcessHandle.of(pid)
                .filter(ProcessHandle::isAlive)
                .filter(process -> processStart(process) == processStart)
                .isPresent();
    }

    String label() {
        return agent.isEmpty() ? project : project + " (" + agent + ")";
    }

    static long processStart(ProcessHandle process) {
        return process.info().startInstant().map(Instant::toEpochMilli).orElse(0L);
    }

    Properties toProperties() {
        Properties properties = new Properties();
        properties.setProperty("pid", Long.toString(pid));
        properties.setProperty("process-start", Long.toString(processStart));
        properties.setProperty("queued-at", queuedAt.toString());
        properties.setProperty("running", Boolean.toString(running));
        properties.setProperty("estimate-mb", Long.toString(estimate));
        properties.setProperty("project", project);
        properties.setProperty("agent", agent);
        return properties;
    }

    static Optional<Ticket> from(Properties properties) {
        try {
            return Optional.of(new Ticket(
                    Long.parseLong(properties.getProperty("pid")),
                    Long.parseLong(properties.getProperty("process-start")),
                    Instant.parse(properties.getProperty("queued-at", "")),
                    Boolean.parseBoolean(properties.getProperty("running")),
                    Long.parseLong(properties.getProperty("estimate-mb")),
                    properties.getProperty("project", "unknown"),
                    properties.getProperty("agent", "")));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }
}

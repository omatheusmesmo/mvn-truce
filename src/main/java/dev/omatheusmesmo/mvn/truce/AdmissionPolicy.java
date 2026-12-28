package dev.omatheusmesmo.mvn.truce;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.ToLongFunction;

final class AdmissionPolicy {

    /**
     * Smaller builds may pass one that does not fit yet, but not forever. The limit does not count while no build is
     * running: then other programs hold the memory, and keeping it free for the large build would not help it.
     */
    static final Duration PASSING_LIMIT = Duration.ofMinutes(2);

    private final long reserve;
    private final ToLongFunction<Ticket> usage;

    AdmissionPolicy(long reserve, ToLongFunction<Ticket> usage) {
        this.reserve = reserve;
        this.usage = usage;
    }

    Decision decide(Ticket mine, List<Ticket> others, MemorySnapshot memory, Instant now) {
        List<Ticket> running = others.stream().filter(Ticket::running).toList();
        long expected = running.stream()
                .mapToLong(ticket -> Math.max(0, ticket.estimate() - usage.applyAsLong(ticket)))
                .sum();
        long free = memory.available() - expected - reserve;

        if (running.stream().anyMatch(mine::sharesOutputWith)) {
            return new Decision(Decision.Outcome.WAIT_FOR_DIRECTORY, free);
        }
        if (running.isEmpty() && mine.estimate() + reserve > memory.total()) {
            return new Decision(Decision.Outcome.START_TOO_LARGE, free);
        }
        if (mine.estimate() > free) {
            return new Decision(Decision.Outcome.WAIT_FOR_MEMORY, free);
        }
        long left = free;
        for (Ticket ahead : queueBefore(mine, others)) {
            boolean keepsItsPlace =
                    !running.isEmpty() && ahead.queuedAt().plus(PASSING_LIMIT).isBefore(now);
            if (keepsItsPlace || ahead.estimate() <= left) {
                left -= ahead.estimate();
            }
        }
        return new Decision(mine.estimate() <= left ? Decision.Outcome.START : Decision.Outcome.WAIT_FOR_TURN, free);
    }

    /** Whether a build that waited the longest time may start without room: one at a time, in the order of the queue. */
    static boolean mayForce(Ticket mine, List<Ticket> others) {
        return queueBefore(mine, others).isEmpty()
                && others.stream().noneMatch(ticket -> ticket.state() == Ticket.State.FORCED);
    }

    private static List<Ticket> queueBefore(Ticket mine, List<Ticket> others) {
        return others.stream()
                .filter(ticket -> !ticket.running())
                .filter(ticket -> Ticket.QUEUE.compare(ticket, mine) < 0)
                .sorted(Ticket.QUEUE)
                .toList();
    }
}

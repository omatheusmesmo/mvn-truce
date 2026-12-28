package dev.omatheusmesmo.mvn.truce;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.ToLongFunction;

final class AdmissionPolicy {

    /** Smaller builds may pass one that does not fit yet, but not forever. */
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

        if (running.isEmpty() && mine.estimate() + reserve > memory.total()) {
            return new Decision(Decision.Outcome.START_TOO_LARGE, free);
        }
        if (mine.estimate() > free) {
            return new Decision(Decision.Outcome.WAIT_FOR_MEMORY, free);
        }
        long left = free;
        for (Ticket ahead : queueBefore(mine, others)) {
            boolean waitedLong = ahead.queuedAt().plus(PASSING_LIMIT).isBefore(now);
            if (waitedLong || ahead.estimate() <= left) {
                left -= ahead.estimate();
            }
        }
        return new Decision(mine.estimate() <= left ? Decision.Outcome.START : Decision.Outcome.WAIT_FOR_TURN, free);
    }

    private static List<Ticket> queueBefore(Ticket mine, List<Ticket> others) {
        return others.stream()
                .filter(ticket -> !ticket.running())
                .filter(ticket -> Ticket.QUEUE.compare(ticket, mine) < 0)
                .sorted(Ticket.QUEUE)
                .toList();
    }
}

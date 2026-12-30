package dev.omatheusmesmo.mvn.truce;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

final class AdmissionPolicy {

    /**
     * Smaller builds may pass one that does not fit yet, but not forever. The limit does not count while no build is
     * running that will end by itself: then keeping the memory free for the large build would not help it.
     */
    static final Duration PASSING_LIMIT = Duration.ofMinutes(2);

    /**
     * How long a build waits for room that only other programs can make. The queue does not know when they give their
     * memory back, if ever.
     */
    static final Duration WAIT_FOR_OTHER_PROGRAMS = Duration.ofMinutes(2);

    /** How long a build needs to show what it takes. */
    static final Duration SETTLING = Duration.ofMinutes(1);

    /**
     * The part of the memory that even a build that waited long enough leaves alone. With a full swap, systemd-oomd ends
     * a whole terminal once less than a tenth is available.
     */
    private static final int UNTOUCHED_PART = 8;

    private final long reserve;

    AdmissionPolicy(long reserve) {
        this.reserve = reserve;
    }

    /** @param usage megabytes that running builds use, by process id; a build that is missing has used nothing yet */
    Decision decide(
            Ticket mine, List<Ticket> others, MemorySnapshot memory, Map<Long, Long> usage, Instant now) {
        List<Ticket> builds = withMemory(others);
        List<Ticket> running = builds.stream().filter(Ticket::running).toList();
        boolean noneWillEnd = noneWillEnd(builds);
        long expected = running.stream()
                .filter(ticket -> !ticket.longRunning() || ticket.startedWithin(SETTLING, now))
                .mapToLong(ticket -> Math.max(0, ticket.estimate() - usage.getOrDefault(ticket.pid(), 0L)))
                .sum();
        long free = memory.available() - expected - reserve;

        if (others.stream().anyMatch(mine::hasToWaitFor)) {
            return new Decision(Decision.Outcome.WAIT_FOR_DIRECTORY, free, reserve);
        }
        if (mine.inside()) {
            return new Decision(Decision.Outcome.START, free, reserve);
        }
        if (noneWillEnd && mine.estimate() + reserve > memory.total()) {
            return new Decision(Decision.Outcome.START_TOO_LARGE, free, reserve);
        }
        if (mine.estimate() > free) {
            return new Decision(Decision.Outcome.WAIT_FOR_MEMORY, free, reserve);
        }
        long left = free;
        for (Ticket ahead : queueBefore(mine, others)) {
            boolean keepsItsPlace =
                    !noneWillEnd && Duration.between(ahead.queuedAt(), now).compareTo(PASSING_LIMIT) > 0;
            if (keepsItsPlace || ahead.estimate() <= left) {
                left -= ahead.estimate();
            }
        }
        return new Decision(mine.estimate() <= left ? Decision.Outcome.START : Decision.Outcome.WAIT_FOR_TURN, free, reserve);
    }

    /**
     * Whether a build that waited long enough may start without room. The build that came first goes first, whoever
     * started it, and the memory of the last one that started has to show before the next one follows. It may use the
     * reserve, but not all of it while a build runs that will end and give its memory back.
     */
    static boolean mayForce(Ticket mine, List<Ticket> others, Decision decision, MemorySnapshot memory, Instant now) {
        List<Ticket> builds = withMemory(others);
        return builds.stream().noneMatch(ticket -> ticket.startedWithin(SETTLING, now))
                && waitingForMemory(others).noneMatch(ticket -> Ticket.ARRIVAL.compare(ticket, mine) < 0)
                && (noneWillEnd(builds) || leavesEnough(mine, decision, memory));
    }

    /**
     * Whether a build without room has to wait no longer than {@link #WAIT_FOR_OTHER_PROGRAMS}. Starting so early must
     * not take the last memory of the computer, also when nothing else runs that will end.
     */
    static boolean waitsOnlyForOtherPrograms(
            Ticket mine, List<Ticket> others, Decision decision, MemorySnapshot memory) {
        boolean decided = decision.outcome() == Decision.Outcome.WAIT_FOR_MEMORY
                || decision.outcome() == Decision.Outcome.WAIT_FOR_TURN;
        return decided && noneWillEnd(withMemory(others)) && leavesEnough(mine, decision, memory);
    }

    private static boolean leavesEnough(Ticket mine, Decision decision, MemorySnapshot memory) {
        long untouched = Math.min(decision.reserve(), memory.total() / UNTOUCHED_PART);
        return decision.free() + decision.reserve() - mine.estimate() >= untouched;
    }

    /** Whether waiting longer would bring no memory back. */
    private static boolean noneWillEnd(List<Ticket> builds) {
        return builds.stream().filter(Ticket::running).allMatch(Ticket::longRunning);
    }

    private static List<Ticket> queueBefore(Ticket mine, List<Ticket> others) {
        return waitingForMemory(others)
                .filter(ticket -> Ticket.QUEUE.compare(ticket, mine) < 0)
                .sorted(Ticket.QUEUE)
                .toList();
    }

    /** A build inside another one uses memory that already counts for the outer one. */
    private static List<Ticket> withMemory(List<Ticket> tickets) {
        return tickets.stream().filter(ticket -> !ticket.inside()).toList();
    }

    /** A build that waits for a directory could not use the memory, so it holds nobody back. */
    private static Stream<Ticket> waitingForMemory(List<Ticket> tickets) {
        return withMemory(tickets).stream()
                .filter(ticket -> !ticket.running())
                .filter(ticket -> tickets.stream().noneMatch(ticket::hasToWaitFor));
    }
}

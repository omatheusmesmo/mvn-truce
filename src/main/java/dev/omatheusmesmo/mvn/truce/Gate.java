package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Holds a build until its turn comes and its memory is free, or until it has waited long enough. */
final class Gate {

    private static final Duration REMINDER = Duration.ofMinutes(1);

    private final TicketStore store;
    private final AdmissionPolicy policy;
    private final Supplier<MemorySnapshot> memory;
    private final Duration maxWait;
    private final Duration pause;

    Gate(
            TicketStore store,
            AdmissionPolicy policy,
            Supplier<MemorySnapshot> memory,
            Duration maxWait,
            Duration pause) {
        this.store = store;
        this.policy = policy;
        this.memory = memory;
        this.maxWait = maxWait;
        this.pause = pause;
    }

    /** Leaves the ticket marked as running, unless the wait ended without room for the build. */
    Passage enter(Ticket ticket, Consumer<Waiting> onWaiting) throws IOException, InterruptedException {
        long started = System.nanoTime();
        Duration nextNotice = Duration.ZERO;
        store.save(ticket);
        while (true) {
            Attempt attempt = store.exclusively(() -> attempt(ticket));
            Duration waited = Duration.ofNanos(System.nanoTime() - started);
            if (attempt.decision().starts()) {
                return new Passage(true, waited, attempt.decision());
            }
            if (waited.compareTo(maxWait) >= 0) {
                return new Passage(false, waited, attempt.decision());
            }
            if (waited.compareTo(nextNotice) >= 0) {
                onWaiting.accept(new Waiting(ticket, attempt.decision(), attempt.running(), waited));
                nextNotice = waited.plus(REMINDER);
            }
            Thread.sleep(pause.toMillis());
        }
    }

    private Attempt attempt(Ticket ticket) throws IOException {
        List<Ticket> others = store.alive().stream()
                .filter(other -> other.pid() != ticket.pid())
                .toList();
        Decision decision = policy.decide(ticket, others, memory.get(), Instant.now());
        if (decision.starts()) {
            store.save(ticket.admitted());
        }
        return new Attempt(decision, others.stream().filter(Ticket::running).toList());
    }

    private record Attempt(Decision decision, List<Ticket> running) {
    }

    record Waiting(Ticket ticket, Decision decision, List<Ticket> running, Duration waited) {
    }

    record Passage(boolean admitted, Duration waited, Decision decision) {
    }
}

package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Holds a build until its turn comes and its memory is free, or until it has waited long enough. */
final class Gate {

    /** Builds that ran out of time start one by one, but none waits longer than this many times the setting. */
    static final int LONGEST_WAIT = 2;

    private static final Duration REMINDER = Duration.ofMinutes(1);

    private final TicketStore store;
    private final AdmissionPolicy policy;
    private final Supplier<MemorySnapshot> memory;
    private final Duration maxWait;
    private final TimeoutAction onTimeout;
    private final Duration pause;

    Gate(
            TicketStore store,
            AdmissionPolicy policy,
            Supplier<MemorySnapshot> memory,
            TruceConfig config,
            Duration pause) {
        this.store = store;
        this.policy = policy;
        this.memory = memory;
        this.maxWait = config.maxWait();
        this.onTimeout = config.onTimeout();
        this.pause = pause;
    }

    /** Leaves a ticket only for a build that starts. */
    Passage enter(Ticket ticket, Consumer<Waiting> onWaiting) throws IOException, InterruptedException {
        boolean started = false;
        try {
            store.save(ticket);
            Passage passage = queue(ticket, onWaiting);
            started = passage.result() != Result.REFUSED;
            return passage;
        } finally {
            if (!started) {
                store.remove(ticket.pid());
            }
        }
    }

    private Passage queue(Ticket ticket, Consumer<Waiting> onWaiting) throws IOException, InterruptedException {
        long began = System.nanoTime();
        Duration nextNotice = Duration.ZERO;
        while (true) {
            Duration waited = Duration.ofNanos(System.nanoTime() - began);
            Attempt attempt = store.exclusively(() -> attempt(ticket, waited));
            if (attempt.result().isPresent()) {
                return new Passage(attempt.result().get(), waited, attempt.decision());
            }
            if (waited.compareTo(nextNotice) >= 0) {
                onWaiting.accept(new Waiting(ticket, attempt.decision(), attempt.running(), waited));
                nextNotice = waited.plus(REMINDER);
            }
            Thread.sleep(pause.toMillis());
        }
    }

    private Attempt attempt(Ticket ticket, Duration waited) throws IOException {
        store.clean(Instant.now());
        List<Ticket> others = store.alive().stream()
                .filter(other -> other.pid() != ticket.pid())
                .toList();
        Decision decision = policy.decide(ticket, others, memory.get(), Instant.now());
        Optional<Result> result = result(ticket, others, decision, waited);
        if (result.filter(Result.ADMITTED::equals).isPresent()) {
            store.save(ticket.in(Ticket.State.RUNNING));
        } else if (result.filter(Result.FORCED::equals).isPresent()) {
            store.save(ticket.in(Ticket.State.FORCED));
        }
        return new Attempt(result, decision, others.stream().filter(Ticket::running).toList());
    }

    /** Empty while the build has to keep waiting. */
    private Optional<Result> result(Ticket ticket, List<Ticket> others, Decision decision, Duration waited) {
        if (decision.starts()) {
            return Optional.of(Result.ADMITTED);
        }
        if (waited.compareTo(maxWait) < 0) {
            return Optional.empty();
        }
        if (onTimeout == TimeoutAction.FAIL) {
            return Optional.of(Result.REFUSED);
        }
        boolean waitedTooLong = waited.compareTo(maxWait.multipliedBy(LONGEST_WAIT)) >= 0;
        return waitedTooLong || AdmissionPolicy.mayForce(ticket, others)
                ? Optional.of(Result.FORCED)
                : Optional.empty();
    }

    enum Result {
        ADMITTED,
        FORCED,
        REFUSED
    }

    private record Attempt(Optional<Result> result, Decision decision, List<Ticket> running) {
    }

    record Waiting(Ticket ticket, Decision decision, List<Ticket> running, Duration waited) {
    }

    record Passage(Result result, Duration waited, Decision decision) {
    }
}

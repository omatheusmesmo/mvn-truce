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
            store.exclusively(() -> save(ticket));
            Passage passage = queue(ticket, onWaiting);
            started = passage.result() != Result.REFUSED;
            return passage;
        } finally {
            if (!started) {
                store.remove(ticket);
            }
        }
    }

    private Ticket save(Ticket ticket) throws IOException {
        store.save(ticket);
        return ticket;
    }

    private Passage queue(Ticket queued, Consumer<Waiting> onWaiting) throws IOException, InterruptedException {
        long began = System.nanoTime();
        Duration nextNotice = Duration.ZERO;
        boolean announced = false;
        Ticket ticket = queued;
        while (true) {
            Duration waited = Duration.ofNanos(System.nanoTime() - began);
            Ticket mine = ticket;
            Attempt attempt = store.exclusively(() -> attempt(mine, waited));
            ticket = attempt.ticket();
            if (attempt.result().isPresent()) {
                return new Passage(attempt.ticket(), attempt.result().get(), waited, attempt.decision(), announced);
            }
            if (waited.compareTo(nextNotice) >= 0) {
                onWaiting.accept(new Waiting(ticket, attempt.decision(), attempt.running(), waited));
                announced = true;
                nextNotice = waited.plus(REMINDER);
            }
            Thread.sleep(pause.toMillis());
        }
    }

    private Attempt attempt(Ticket ticket, Duration waited) throws IOException {
        Instant now = Instant.now();
        store.clean(now);
        List<Ticket> others = store.alive().stream()
                .filter(other -> !other.id().equals(ticket.id()))
                .toList();
        Decision decision = policy.decide(ticket, others, memory.get(), now);
        Optional<Result> result = result(ticket, others, decision, waited, now);
        if (result.isPresent() && result.get() != Result.REFUSED) {
            Ticket started = ticket.started(now);
            store.save(started);
            return new Attempt(result, decision, List.of(), started);
        }
        return new Attempt(result, decision, inTheWay(ticket, others, decision), explained(ticket, decision));
    }

    /** Writes only when the reason changes, since every waiting build comes here once per second. */
    private Ticket explained(Ticket ticket, Decision decision) throws IOException {
        return ticket.waitingFor().equals(Optional.of(decision.reason()))
                ? ticket
                : save(ticket.waitingFor(decision.reason()));
    }

    private static List<Ticket> inTheWay(Ticket ticket, List<Ticket> others, Decision decision) {
        boolean directory = decision.outcome() == Decision.Outcome.WAIT_FOR_DIRECTORY;
        return others.stream()
                .filter(Ticket::running)
                .filter(other -> directory ? ticket.hasToWaitFor(other) : !other.inside())
                .toList();
    }

    /** Empty while the build has to keep waiting. */
    private Optional<Result> result(
            Ticket ticket, List<Ticket> others, Decision decision, Duration waited, Instant now) {
        if (decision.starts()) {
            return Optional.of(Result.ADMITTED);
        }
        if (waited.compareTo(maxWait) < 0) {
            return Optional.empty();
        }
        if (onTimeout == TimeoutAction.FAIL) {
            return Optional.of(Result.REFUSED);
        }
        return decision.outcome() != Decision.Outcome.WAIT_FOR_DIRECTORY
                        && AdmissionPolicy.mayForce(ticket, others, now)
                ? Optional.of(Result.FORCED)
                : Optional.empty();
    }

    enum Result {
        ADMITTED,
        FORCED,
        REFUSED
    }

    private record Attempt(Optional<Result> result, Decision decision, List<Ticket> running, Ticket ticket) {
    }

    /** @param running the builds that this one waits for */
    record Waiting(Ticket ticket, Decision decision, List<Ticket> running, Duration waited) {
    }

    /**
     * @param ticket    as the other builds see it now
     * @param announced whether somebody was told that the build waits
     */
    record Passage(Ticket ticket, Result result, Duration waited, Decision decision, boolean announced) {
    }
}

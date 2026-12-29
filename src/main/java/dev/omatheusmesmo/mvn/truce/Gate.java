package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Holds a build until its turn comes and its memory is free, or until it has waited long enough.
 *
 * <p>Decisions need the lock of the queue. When another process keeps it, a build that already waits goes on waiting,
 * and a new one starts without the queue. Neither starts while a running build has one of its directories, which the
 * tickets tell without the lock.
 */
final class Gate {

    private static final Duration REMINDER = Duration.ofMinutes(1);

    private final TicketStore store;
    private final AdmissionPolicy policy;
    private final Supplier<MemorySnapshot> memory;
    private final Function<Set<Long>, Map<Long, Long>> usage;
    private final Duration maxWait;
    private final TimeoutAction onTimeout;
    private final Duration pause;

    /** @param usage megabytes that processes use together with everything they started */
    Gate(
            TicketStore store,
            AdmissionPolicy policy,
            Supplier<MemorySnapshot> memory,
            Function<Set<Long>, Map<Long, Long>> usage,
            TruceConfig config,
            Duration pause) {
        this.store = store;
        this.policy = policy;
        this.memory = memory;
        this.usage = usage;
        this.maxWait = config.maxWait();
        this.onTimeout = config.onTimeout();
        this.pause = pause;
    }

    /** Leaves a ticket only for a build that starts. */
    Passage enter(Ticket ticket, Consumer<Waiting> onWaiting) throws IOException, InterruptedException {
        boolean started = false;
        try {
            Passage passage = new Visit(ticket).queue(onWaiting);
            started = passage.result() != Result.REFUSED;
            return passage;
        } finally {
            if (!started) {
                store.remove(ticket);
            }
        }
    }

    /** One build on its way through the queue. */
    private final class Visit {

        private final long began = System.nanoTime();
        private Ticket ticket;
        private boolean decidedBefore;
        private Optional<TicketStore.LockedException> locked = Optional.empty();

        Visit(Ticket ticket) {
            this.ticket = ticket;
        }

        Passage queue(Consumer<Waiting> onWaiting) throws IOException, InterruptedException {
            Duration nextNotice = Duration.ZERO;
            boolean announced = false;
            while (true) {
                Attempt attempt = attempt();
                Duration waited = waited();
                if (attempt.result().isPresent()) {
                    return new Passage(
                            ticket, attempt.result().get(), waited, attempt.decision(), announced, lockHolder());
                }
                if (waited.compareTo(nextNotice) >= 0) {
                    onWaiting.accept(
                            new Waiting(ticket, attempt.decision(), attempt.running(), waited, lockHolder()));
                    announced = true;
                    nextNotice = waited.plus(REMINDER);
                }
                Thread.sleep(locked.isEmpty() ? pause.toMillis() : uneven(pause));
            }
        }

        private Attempt attempt() throws IOException, InterruptedException {
            Map<Long, Long> used = usage.apply(
                    store.alive().stream().filter(Ticket::running).map(Ticket::pid).collect(Collectors.toSet()));
            boolean freeLastTime = locked.isEmpty();
            locked = Optional.empty();
            try {
                TicketStore.Action<Attempt> decision = () -> decide(used);
                Attempt attempt = freeLastTime ? store.exclusively(decision) : store.exclusively(pause, decision);
                decidedBefore = true;
                return attempt;
            } catch (TicketStore.LockedException e) {
                locked = Optional.of(e);
                return decide(used);
            }
        }

        private Attempt decide(Map<Long, Long> used) throws IOException {
            Instant now = Instant.now();
            if (locked.isEmpty()) {
                store.clean(now);
            }
            List<Ticket> others = others();
            Decision decision = policy.decide(ticket, others, memory.get(), used, now);
            boolean withoutQueue = locked.isPresent()
                    && !ticket.inside()
                    && decision.outcome() != Decision.Outcome.WAIT_FOR_DIRECTORY;
            if (withoutQueue && decidedBefore) {
                decision = decision.with(Decision.Outcome.WAIT_FOR_LOCK);
            }
            Optional<Result> result = withoutQueue && !decidedBefore
                    ? Optional.of(Result.UNDECIDED)
                    : result(ticket, others, decision, waited(), now);
            if (result.isPresent() && result.get() != Result.REFUSED && !start(now)) {
                decision = decision.with(Decision.Outcome.WAIT_FOR_DIRECTORY);
                result = Optional.empty();
            }
            if (result.isEmpty()) {
                explain(decision);
            }
            return new Attempt(result, decision, inTheWay(ticket, others, decision));
        }

        /**
         * Without the lock two builds can decide at the same time, and a process that was suspended can go on with an
         * old decision. So a build first says that it has its directories, and then looks whether another one does.
         * When both see each other, both step back.
         */
        private boolean start(Instant now) throws IOException {
            Ticket started = ticket.started(now);
            store.save(started);
            if (others().stream().anyMatch(ticket::hasToWaitFor)) {
                store.save(ticket);
                return false;
            }
            ticket = started;
            return true;
        }

        /** Writes only when the reason changes, since every waiting build comes here once per second. */
        private void explain(Decision decision) throws IOException {
            if (!ticket.waitingFor().equals(Optional.of(decision.reason()))) {
                ticket = ticket.waitingFor(decision.reason());
                store.save(ticket);
            }
        }

        private List<Ticket> others() throws IOException {
            return store.alive().stream()
                    .filter(other -> !other.id().equals(ticket.id()))
                    .filter(other -> other.running() || takesPart(other))
                    .toList();
        }

        /**
         * Nobody waits behind a build that cannot start: one that is suspended, for example with Ctrl-Z, or the one
         * that blocks the queue. A suspended build that runs is another matter, since it keeps its directories and
         * memory.
         */
        private boolean takesPart(Ticket waiting) {
            return !ProcessTable.suspended(waiting.pid())
                    && locked.filter(lock -> lock.heldBy(waiting.pid())).isEmpty();
        }

        private Duration waited() {
            return Duration.ofNanos(System.nanoTime() - began);
        }

        private Optional<String> lockHolder() {
            return locked.map(Throwable::getMessage);
        }
    }

    /** Builds that stepped back for each other must not meet again. */
    private static long uneven(Duration pause) {
        return pause.toMillis() + ThreadLocalRandom.current().nextLong(pause.toMillis() + 1);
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
        /** A new build that the queue could not decide about. */
        UNDECIDED,
        REFUSED
    }

    private record Attempt(Optional<Result> result, Decision decision, List<Ticket> running) {
    }

    /**
     * @param running    the builds that this one waits for
     * @param lockHolder who keeps the queue from deciding
     */
    record Waiting(
            Ticket ticket, Decision decision, List<Ticket> running, Duration waited, Optional<String> lockHolder) {
    }

    /**
     * @param ticket     as the other builds see it now
     * @param announced  whether somebody was told that the build waits
     * @param lockHolder who keeps the queue from deciding
     */
    record Passage(
            Ticket ticket,
            Result result,
            Duration waited,
            Decision decision,
            boolean announced,
            Optional<String> lockHolder) {
    }
}

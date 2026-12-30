package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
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

    /** How much of its waiting time a build can lose when it is stopped and started again. */
    private static final Duration RECORDED = Duration.ofSeconds(5);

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

    /** Leaves a ticket only for a build that starts, or for one that is stopped while it waits. */
    Passage enter(Ticket ticket, Observer observer) throws IOException, InterruptedException {
        boolean started = false;
        try {
            Passage passage = new Visit(ticket).queue(observer);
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
        private boolean returned;
        private Duration earlier = Duration.ZERO;
        private Optional<TicketStore.LockedException> locked = Optional.empty();
        private List<Ticket> ended = List.of();

        Visit(Ticket ticket) {
            this.ticket = ticket;
        }

        Passage queue(Observer observer) throws IOException, InterruptedException {
            Duration nextNotice = Duration.ZERO;
            boolean announced = false;
            while (true) {
                boolean returnedBefore = returned;
                Attempt attempt = attempt();
                Duration waited = waited();
                ended.forEach(observer::found);
                ended = List.of();
                if (returned && !returnedBefore) {
                    observer.returned(earlier);
                }
                if (attempt.result().isPresent()) {
                    return new Passage(
                            ticket, attempt.result().get(), waited, attempt.decision(), announced, lockHolder());
                }
                if (waited.compareTo(nextNotice) >= 0) {
                    observer.waits(new Waiting(
                            ticket, attempt.decision(), attempt.running(), waited, !announced, lockHolder()));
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
                ended = store.clean(now);
                if (!decidedBefore) {
                    takePlaceBack(now);
                }
            }
            List<Ticket> others = others();
            MemorySnapshot snapshot = memory.get();
            Decision decision = policy.decide(ticket, others, snapshot, used, now);
            boolean withoutQueue = locked.isPresent()
                    && !ticket.inside()
                    && decision.outcome() != Decision.Outcome.WAIT_FOR_DIRECTORY;
            if (withoutQueue && decidedBefore) {
                decision = decision.with(Decision.Outcome.WAIT_FOR_LOCK);
            }
            Optional<Result> result = withoutQueue && !decidedBefore
                    ? Optional.of(Result.UNDECIDED)
                    : result(ticket, others, decision, snapshot, waited(), now);
            if (result.isPresent() && result.get() != Result.REFUSED && !start(now)) {
                decision = decision.with(Decision.Outcome.WAIT_FOR_DIRECTORY);
                result = Optional.empty();
            }
            if (result.isEmpty()) {
                explain(decision);
            }
            return new Attempt(result, decision, inTheWay(ticket, others, decision));
        }

        /** Only once, since the file that kept the place is gone afterwards. */
        private void takePlaceBack(Instant now) throws IOException {
            Optional<Ticket> place = store.placeOf(ticket, now);
            if (place.isPresent()) {
                ticket = ticket.inPlaceOf(place.get());
                show();
                store.remove(place.get());
                earlier = ticket.waited();
                returned = true;
            }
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

        /** Does not write each time, since every waiting build comes here once per second. */
        private void explain(Decision decision) {
            Duration waited = waited();
            if (!ticket.waitingFor().equals(Optional.of(decision.reason()))
                    || waited.minus(ticket.waited()).compareTo(RECORDED) >= 0) {
                ticket = ticket.waiting(decision.reason(), waited);
                show();
            }
        }

        /** Without space on the disk the others do not see this build, and it still has to wait for them. */
        private void show() {
            try {
                store.save(ticket);
            } catch (IOException e) {
                return;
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
            return earlier.plusNanos(System.nanoTime() - began);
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
            Ticket ticket,
            List<Ticket> others,
            Decision decision,
            MemorySnapshot snapshot,
            Duration waited,
            Instant now) {
        if (decision.starts()) {
            return Optional.of(Result.ADMITTED);
        }
        boolean longEnough = waited.compareTo(maxWait) >= 0;
        if (onTimeout == TimeoutAction.FAIL) {
            return longEnough ? Optional.of(Result.REFUSED) : Optional.empty();
        }
        if (!longEnough
                && (waited.compareTo(AdmissionPolicy.WAIT_FOR_OTHER_PROGRAMS) < 0
                        || !AdmissionPolicy.waitsOnlyForOtherPrograms(ticket, others, decision, snapshot))) {
            return Optional.empty();
        }
        return decision.outcome() != Decision.Outcome.WAIT_FOR_DIRECTORY
                        && AdmissionPolicy.mayForce(ticket, others, decision, snapshot, now)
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
     * @param first      whether nobody was told before
     * @param lockHolder who keeps the queue from deciding
     */
    record Waiting(
            Ticket ticket,
            Decision decision,
            List<Ticket> running,
            Duration waited,
            boolean first,
            Optional<String> lockHolder) {
    }

    /** Somebody who wants to know what happens to a build in the queue. */
    @FunctionalInterface
    interface Observer {

        void waits(Waiting waiting);

        /** The build has the place back that it had before it was stopped. */
        default void returned(Duration waitedBefore) {
        }

        /** This build deleted the ticket of one that was killed while it ran, or that left the queue. */
        default void found(Ticket ended) {
        }
    }

    /**
     * @param ticket     as the other builds see it now
     * @param waited     includes the time before the build was stopped and started again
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

package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GateTest {

    private static final MemorySnapshot ROOM = new MemorySnapshot(16_000, 10_000);
    private static final MemorySnapshot NO_ROOM = new MemorySnapshot(16_000, 100);
    private static final MemorySnapshot ROOM_FOR_ONE = new MemorySnapshot(16_000, 4_000);
    private static final Duration MAX_WAIT = Duration.ofMillis(300);
    private static final Duration LONGER_WAIT = AdmissionPolicy.WAIT_FOR_OTHER_PROGRAMS.plusSeconds(2);
    private static final Instant ARRIVED = Instant.parse("2026-12-28T12:00:00Z");

    @TempDir
    Path home;

    private TicketStore store;
    private Process other;

    @BeforeEach
    void create() throws IOException {
        store = new TicketStore(home, ProcessTable.namespace(), Duration.ofMillis(100));
        other = new ProcessBuilder("sleep", "60").start();
    }

    @AfterEach
    void stop() {
        other.destroyForcibly();
    }

    @Test
    void aBuildThatStartsKeepsItsTicket() throws Exception {
        Ticket ticket = ticketOf(ProcessHandle.current());

        assertEquals(Gate.Result.ADMITTED, enter(ticket, () -> ROOM, "run").result());
        assertFalse(enter(ticket, () -> ROOM, "run").announced());
        assertEquals(1, store.alive().size());
        assertTrue(store.alive().get(0).startedWithin(Duration.ofMinutes(1), Instant.now()));
    }

    @Test
    void aBuildThatIsRefusedLeavesTheQueue() throws Exception {
        assertEquals(
                Gate.Result.REFUSED,
                enter(ticketOf(ProcessHandle.current()), () -> NO_ROOM, "fail").result());
        assertEquals(List.of(), store.alive());
    }

    @Test
    void aBuildLeavesTheQueueAfterAProblem() {
        assertThrows(
                IllegalStateException.class,
                () -> enter(
                        ticketOf(ProcessHandle.current()),
                        () -> {
                            throw new IllegalStateException("unreadable");
                        },
                        "run"));
        assertEquals(List.of(), alive());
    }

    @Test
    void usesPartOfTheReserveAfterTheLongestWait() throws Exception {
        store.save(ticketOf(other.toHandle()).started(Instant.now().minus(AdmissionPolicy.SETTLING)));
        List<Gate.Waiting> notices = new ArrayList<>();

        Gate.Passage passage = gate(() -> new MemorySnapshot(6_000, 4_800), "run").enter(ticketOf(ProcessHandle.current()), notices::add);

        assertEquals(Gate.Result.FORCED, passage.result());
        assertTrue(passage.waited().compareTo(MAX_WAIT) >= 0);
        assertTrue(passage.announced());
        assertEquals(1, notices.size());
        assertEquals(1, notices.get(0).running().size());
    }

    /** For example when the disk is full. */
    @Test
    void aBuildThatCannotWriteWhyItWaitsGoesOnWaiting() throws Exception {
        store.save(inSharedDirectory(other.toHandle()).started(Instant.now()));
        File builds = home.resolve("builds").toFile();
        AtomicInteger decisions = new AtomicInteger();
        Supplier<MemorySnapshot> memory = () -> {
            builds.setWritable(decisions.incrementAndGet() >= 4);
            if (decisions.get() == 4) {
                other.destroyForcibly().onExit().join();
            }
            return ROOM;
        };

        Gate.Passage passage = enter(inSharedDirectory(ProcessHandle.current()), memory, "run");

        assertEquals(Gate.Result.ADMITTED, passage.result());
        assertEquals(5, decisions.get());
    }

    @Test
    void whatAKilledBuildSawIsNotLost() throws Exception {
        Ticket running = inSharedDirectory(other.toHandle()).started(Instant.now()).with(new Ticket.Seen(700, 3));
        store.save(running);
        other.destroyForcibly().waitFor();
        List<Ticket> found = new ArrayList<>();

        gate(() -> ROOM, "run").enter(ticketOf(ProcessHandle.current()), new Gate.Observer() {

            @Override
            public void waits(Gate.Waiting waiting) {
                throw new IllegalStateException("nothing to wait for");
            }

            @Override
            public void found(Ticket killed) {
                found.add(killed);
            }
        });

        assertEquals(List.of(running), found);
    }

    @Test
    void theQueueShowsWhyABuildWaits() throws Exception {
        List<Optional<String>> reasons = new ArrayList<>();

        gate(() -> NO_ROOM, "fail").enter(ticketOf(ProcessHandle.current()), waiting -> reasons.add(alive().get(0).waitingFor()));

        assertEquals(List.of(Optional.of("memory")), reasons);
    }

    @Test
    void doesNotStartWithoutRoomRightAfterAnotherBuild() throws Exception {
        store.save(ticketOf(other.toHandle()).started(Instant.now()));
        endOtherAfter(MAX_WAIT.multipliedBy(3));

        Gate.Passage passage = enter(ticketOf(ProcessHandle.current()), () -> NO_ROOM, "run");

        assertEquals(Gate.Result.FORCED, passage.result());
        assertTrue(passage.waited().compareTo(MAX_WAIT.multipliedBy(2)) > 0);
    }

    @Test
    void waitsNoLongerThanItHasToForOtherPrograms() throws Exception {
        MemorySnapshot roomInTheReserve = new MemorySnapshot(4_000, 2_500);

        Gate.Passage early = enterAfterWaitingForOtherPrograms(roomInTheReserve, "run");
        Gate.Passage withTooLittleLeft = enterAfterWaitingForOtherPrograms(new MemorySnapshot(4_000, 2_499), "run");
        Gate.Passage refused = enterAfterWaitingForOtherPrograms(roomInTheReserve, "fail");

        assertEquals(Gate.Result.FORCED, early.result());
        assertTrue(early.waited().compareTo(LONGER_WAIT) < 0, early.waited().toString());
        assertEquals(Gate.Result.FORCED, withTooLittleLeft.result());
        assertTrue(withTooLittleLeft.waited().compareTo(LONGER_WAIT) >= 0, withTooLittleLeft.waited().toString());
        assertEquals(Gate.Result.REFUSED, refused.result());
        assertTrue(refused.waited().compareTo(LONGER_WAIT) >= 0, refused.waited().toString());
    }

    @Test
    void waitsForARunningBuildWhenTheComputerWouldRunOutOfMemory() throws Exception {
        store.save(ticketOf(other.toHandle()).started(Instant.now().minus(AdmissionPolicy.SETTLING)));
        endOtherAfter(MAX_WAIT.multipliedBy(3));

        Gate.Passage passage = enter(ticketOf(ProcessHandle.current()), () -> NO_ROOM, "run");

        assertFalse(other.isAlive());
        assertEquals(Gate.Result.FORCED, passage.result());
        assertTrue(passage.waited().compareTo(MAX_WAIT.multipliedBy(2)) > 0);
    }

    @Test
    void waitsForADirectoryForAsLongAsItTakes() throws Exception {
        store.save(inSharedDirectory(other.toHandle()).started(Instant.now().minus(AdmissionPolicy.SETTLING)));
        endOtherAfter(MAX_WAIT.multipliedBy(3));

        Gate.Passage passage = enter(inSharedDirectory(ProcessHandle.current()), () -> ROOM, "run");

        assertEquals(Gate.Result.ADMITTED, passage.result());
        assertTrue(passage.waited().compareTo(MAX_WAIT.multipliedBy(2)) > 0);
    }

    @Test
    void aBuildThatWaitsForADirectoryCanBeRefused() throws Exception {
        store.save(inSharedDirectory(other.toHandle()).started(Instant.now()));

        assertEquals(
                Gate.Result.REFUSED,
                enter(inSharedDirectory(ProcessHandle.current()), () -> ROOM, "fail").result());
    }

    @Test
    void aBuildThatWaitsForADirectoryStaysWhenTheLockIsTaken() throws Exception {
        store.save(inSharedDirectory(other.toHandle()).started(Instant.now().minus(AdmissionPolicy.SETTLING)));
        try (LockHolder lock = new LockHolder(home)) {
            Gate.Passage passage = gate(() -> ROOM, "run").enter(inSharedDirectory(ProcessHandle.current()), waiting -> {
                lock.take();
                endOtherAfter(MAX_WAIT.multipliedBy(3));
            });

            assertFalse(other.isAlive());
            assertEquals(Gate.Result.FORCED, passage.result());
            assertTrue(passage.lockHolder().orElseThrow().startsWith("process " + lock.process().pid() + " (java) holds "));
        }
    }

    @Test
    void aBuildThatWaitsForMemoryStaysUntilTheLongestWaitWhenTheLockIsTaken() throws Exception {
        AtomicReference<MemorySnapshot> memory = new AtomicReference<>(NO_ROOM);
        try (LockHolder lock = new LockHolder(home)) {
            Gate.Passage passage = gate(memory::get, "run").enter(ticketOf(ProcessHandle.current()), waiting -> {
                lock.take();
                memory.set(ROOM);
            });

            assertEquals(Gate.Result.FORCED, passage.result());
            assertTrue(passage.waited().compareTo(MAX_WAIT) >= 0);
        }
    }

    @Test
    void aBuildDecidesAgainWhenTheLockIsFree() throws Exception {
        AtomicReference<MemorySnapshot> memory = new AtomicReference<>(NO_ROOM);
        try (LockHolder lock = new LockHolder(home)) {
            Gate gate = gate(memory::get, "run", Duration.ofSeconds(30));
            Gate.Passage passage = gate.enter(ticketOf(ProcessHandle.current()), waiting -> {
                lock.take();
                memory.set(ROOM);
                CompletableFuture.delayedExecutor(100, TimeUnit.MILLISECONDS).execute(lock::close);
            });

            assertEquals(Gate.Result.ADMITTED, passage.result());
        }
    }

    @Test
    void aNewBuildWithoutTheLockStillWaitsForItsDirectory() throws Exception {
        store.save(inSharedDirectory(other.toHandle()).started(Instant.now().minus(AdmissionPolicy.SETTLING)));
        endOtherAfter(MAX_WAIT.multipliedBy(3));
        try (LockHolder lock = new LockHolder(home)) {
            lock.take();

            Gate.Passage passage = enter(inSharedDirectory(ProcessHandle.current()), () -> NO_ROOM, "run");

            assertFalse(other.isAlive());
            assertEquals(Gate.Result.UNDECIDED, passage.result());
            assertTrue(store.alive().get(0).running());
        }
    }

    @Test
    void theOneWhoKeepsTheLockIsNotAheadInTheQueue() throws Exception {
        try (LockHolder lock = new LockHolder(home)) {
            Gate.Passage passage = assertTimeoutPreemptively(
                    Duration.ofSeconds(20),
                    () -> gate(() -> NO_ROOM, "run")
                            .enter(in("/work/later", other.toHandle(), ARRIVED.plusSeconds(1)), waiting -> {
                                lock.take();
                                save(ticketOf(lock.process()));
                            }));

            assertEquals(Gate.Result.FORCED, passage.result());
        }
    }

    @Test
    void aSuspendedBuildHoldsNobodyBackUntilItContinues() throws Exception {
        store.save(ticketOf(other.toHandle()));
        Ticket later = in("/work/later", ProcessHandle.current(), ARRIVED.plusSeconds(1));
        signal("STOP");

        Gate.Passage passage =
                assertTimeoutPreemptively(Duration.ofSeconds(20), () -> enter(later, () -> NO_ROOM, "run"));

        assertEquals(Gate.Result.FORCED, passage.result());
        store.remove(later);
        signal("CONT");
        assertEquals(Gate.Result.REFUSED, enter(later, () -> ROOM_FOR_ONE, "fail").result());
        signal("STOP");
        assertEquals(Gate.Result.ADMITTED, enter(later, () -> ROOM_FOR_ONE, "fail").result());
    }

    @Test
    void aSuspendedBuildThatRunsKeepsItsDirectory() throws Exception {
        store.save(inSharedDirectory(other.toHandle()).started(ARRIVED));
        signal("STOP");

        assertEquals(
                Gate.Result.REFUSED,
                enter(inSharedDirectory(ProcessHandle.current()), () -> ROOM, "fail").result());
    }

    @Test
    void theSameBuildTakesItsPlaceBackOnce() throws Exception {
        leavePlace(in("/work/shop", other.toHandle()).waiting("memory", MAX_WAIT.multipliedBy(10)));
        Ticket again = in("/work/shop", ProcessHandle.current(), ARRIVED.plusSeconds(100));
        List<Duration> returned = new ArrayList<>();
        Gate.Observer observer = new Gate.Observer() {

            @Override
            public void waits(Gate.Waiting waiting) {
                throw new IllegalStateException("has already waited long enough");
            }

            @Override
            public void returned(Duration waitedBefore) {
                returned.add(waitedBefore);
            }
        };

        Gate.Passage passage = gate(() -> NO_ROOM, "run").enter(again, observer);

        assertEquals(List.of(MAX_WAIT.multipliedBy(10)), returned);
        assertEquals(Gate.Result.FORCED, passage.result());
        assertEquals(ARRIVED, passage.ticket().queuedAt());
        assertTrue(passage.waited().compareTo(MAX_WAIT.multipliedBy(11)) < 0);
        store.remove(again);
        assertEquals(again.queuedAt(), enter(again, () -> ROOM, "run").ticket().queuedAt());
    }

    @Test
    void anotherBuildDoesNotGetThePlace() throws Exception {
        leavePlace(in("/work/shop", other.toHandle()));
        Ticket elsewhere = in("/work/shop-fix", ProcessHandle.current(), ARRIVED.plusSeconds(100));

        assertEquals(elsewhere.queuedAt(), enter(elsewhere, () -> ROOM, "run").ticket().queuedAt());
    }

    @Test
    void aPlaceThatWasLeftHoldsNobodyBack() throws Exception {
        leavePlace(in("/work/shop", other.toHandle()));

        assertEquals(
                Gate.Result.ADMITTED,
                enter(ticketOf(ProcessHandle.current()), () -> ROOM_FOR_ONE, "fail").result());
    }

    @Test
    void aWaitingBuildRecordsHowLongItHasWaited() throws Exception {
        AtomicReference<Duration> waited = new AtomicReference<>(Duration.ZERO);
        store.save(inSharedDirectory(other.toHandle()).started(Instant.now()));
        CompletableFuture.delayedExecutor(5_500, TimeUnit.MILLISECONDS).execute(() -> {
            waited.set(alive().stream().filter(ticket -> !ticket.running()).findFirst().orElseThrow().waited());
            other.destroyForcibly();
        });

        enter(inSharedDirectory(ProcessHandle.current()), () -> ROOM, "run");

        assertTrue(waited.get().toSeconds() >= 5, waited.get().toString());
    }

    private Gate.Passage enterAfterWaitingForOtherPrograms(MemorySnapshot memory, String onTimeout) throws Exception {
        other.destroyForcibly();
        other = new ProcessBuilder("sleep", "60").start();
        leavePlace(in("/work/shop", other.toHandle()).waiting("memory", AdmissionPolicy.WAIT_FOR_OTHER_PROGRAMS));
        Ticket again = in("/work/shop", ProcessHandle.current());
        try {
            return gate(() -> memory, onTimeout, LONGER_WAIT).enter(again, waiting -> {});
        } finally {
            store.remove(again);
        }
    }

    private void leavePlace(Ticket ticket) throws IOException {
        store.save(ticket);
        other.destroyForcibly().onExit().join();
    }

    private void signal(String name) throws IOException, InterruptedException {
        new ProcessBuilder("kill", "-" + name, Long.toString(other.pid())).start().waitFor();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (ProcessTable.suspended(other.pid()) != name.equals("STOP") && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
    }

    private void save(Ticket ticket) {
        try {
            store.save(ticket);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private void endOtherAfter(Duration time) {
        CompletableFuture.delayedExecutor(time.toMillis(), TimeUnit.MILLISECONDS).execute(other::destroyForcibly);
    }

    private List<Ticket> alive() {
        try {
            return store.alive();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private Gate.Passage enter(Ticket ticket, Supplier<MemorySnapshot> memory, String onTimeout)
            throws IOException, InterruptedException {
        return gate(memory, onTimeout).enter(ticket, waiting -> {});
    }

    private Gate gate(Supplier<MemorySnapshot> memory, String onTimeout) {
        return gate(memory, onTimeout, MAX_WAIT);
    }

    private Gate gate(Supplier<MemorySnapshot> memory, String onTimeout, Duration maxWait) {
        Properties properties = new Properties();
        properties.setProperty("truce.max-wait", maxWait.toString());
        properties.setProperty("truce.on-timeout", onTimeout);
        TruceConfig config =
                TruceConfigLoader.load(properties, Map.of(), home.resolve("none"), home.resolve("none")).config();
        return new Gate(
                store, new AdmissionPolicy(1_000), memory, builds -> Map.of(), config, Duration.ofMillis(20));
    }

    private static Ticket ticketOf(ProcessHandle process) {
        return in("/work/" + process.pid(), process);
    }

    private static Ticket inSharedDirectory(ProcessHandle process) {
        return in("/work/shared", process);
    }

    private static Ticket in(String directory, ProcessHandle process) {
        return in(directory, process, ARRIVED);
    }

    private static Ticket in(String directory, ProcessHandle process, Instant queuedAt) {
        return new Ticket(
                process.pid(),
                ProcessTable.start(process.pid()).orElseThrow(),
                "kind",
                queuedAt,
                Duration.ZERO,
                Optional.empty(),
                Optional.empty(),
                2_000,
                "sample",
                "",
                new Workplace(directory, ""),
                Set.of(directory),
                false,
                false,
                Ticket.Seen.NOTHING);
    }
}

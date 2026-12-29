package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import java.util.function.Supplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GateTest {

    private static final MemorySnapshot ROOM = new MemorySnapshot(16_000, 10_000);
    private static final MemorySnapshot NO_ROOM = new MemorySnapshot(16_000, 100);
    private static final Duration MAX_WAIT = Duration.ofMillis(300);

    @TempDir
    Path home;

    private TicketStore store;
    private Process other;

    @BeforeEach
    void create() throws IOException {
        store = new TicketStore(home);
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
    void startsWithoutRoomAfterTheLongestWait() throws Exception {
        store.save(ticketOf(other.toHandle()).started(Instant.now().minus(AdmissionPolicy.SETTLING)));
        List<Gate.Waiting> notices = new ArrayList<>();

        Gate.Passage passage = gate(() -> NO_ROOM, "run").enter(ticketOf(ProcessHandle.current()), notices::add);

        assertEquals(Gate.Result.FORCED, passage.result());
        assertTrue(passage.waited().compareTo(MAX_WAIT) >= 0);
        assertTrue(passage.announced());
        assertEquals(1, notices.size());
        assertEquals(1, notices.get(0).running().size());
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
        Properties properties = new Properties();
        properties.setProperty("truce.max-wait", MAX_WAIT.toString());
        properties.setProperty("truce.on-timeout", onTimeout);
        TruceConfig config =
                TruceConfigLoader.load(properties, Map.of(), home.resolve("none"), home.resolve("none")).config();
        return new Gate(store, new AdmissionPolicy(1_000, ticket -> 0), memory, config, Duration.ofMillis(20));
    }

    private static Ticket ticketOf(ProcessHandle process) {
        return in("/work/" + process.pid(), process);
    }

    private static Ticket inSharedDirectory(ProcessHandle process) {
        return in("/work/shared", process);
    }

    private static Ticket in(String directory, ProcessHandle process) {
        return new Ticket(
                process.pid(),
                ProcessTable.start(process.pid()).orElseThrow(),
                Instant.parse("2026-12-28T12:00:00Z"),
                Optional.empty(),
                Optional.empty(),
                2_000,
                "sample",
                "",
                new Workplace(directory, ""),
                Set.of(directory),
                false,
                false);
    }
}

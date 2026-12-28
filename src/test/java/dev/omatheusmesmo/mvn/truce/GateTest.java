package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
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
        assertEquals(List.of(ticket.in(Ticket.State.RUNNING)), store.alive());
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
    void waitsLongerWhileAnotherBuildStartedWithoutRoom() throws Exception {
        store.save(ticketOf(other.toHandle()).in(Ticket.State.FORCED));
        List<Gate.Waiting> notices = new ArrayList<>();

        Gate.Passage passage = gate(() -> NO_ROOM, "run").enter(ticketOf(ProcessHandle.current()), notices::add);

        assertEquals(Gate.Result.FORCED, passage.result());
        assertTrue(passage.waited().compareTo(MAX_WAIT.multipliedBy(Gate.LONGEST_WAIT)) >= 0);
        assertEquals(1, notices.size());
        assertEquals(1, notices.get(0).running().size());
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
                TruceConfigLoader.load(properties, Map.of(), home.resolve("none"), home.resolve("none"));
        return new Gate(store, new AdmissionPolicy(1_000, ticket -> 0), memory, config, Duration.ofMillis(20));
    }

    private static Ticket ticketOf(ProcessHandle process) {
        return new Ticket(
                process.pid(),
                Ticket.processStart(process),
                Instant.parse("2026-12-28T12:00:00Z"),
                Ticket.State.WAITING,
                2_000,
                "sample",
                "",
                new Workplace("/work/" + process.pid(), ""),
                true);
    }
}

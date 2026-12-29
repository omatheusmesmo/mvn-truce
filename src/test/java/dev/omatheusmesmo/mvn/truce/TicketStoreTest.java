package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TicketStoreTest {

    @TempDir
    Path home;

    private TicketStore store;

    @BeforeEach
    void create() {
        store = new TicketStore(home);
    }

    @Test
    void keepsTheTicketsOfLivingBuilds() throws IOException {
        Ticket ticket = ticketOf(ProcessHandle.current());
        store.save(ticket);

        assertEquals(List.of(ticket), store.alive());

        store.remove(ticket);
        assertEquals(List.of(), store.alive());
    }

    @Test
    void aKilledBuildDoesNotCount() throws Exception {
        Process process = new ProcessBuilder("sleep", "60").start();
        store.save(ticketOf(process.toHandle()));
        assertEquals(1, store.alive().size());

        process.destroyForcibly().waitFor();

        assertEquals(List.of(), store.alive());
    }

    @Test
    void anotherProcessWithTheSameIdDoesNotCount() throws IOException {
        Ticket own = ticketOf(ProcessHandle.current());
        store.save(new Ticket(
                own.pid(), own.processStart() - 1, "kind", own.queuedAt(), Duration.ZERO, Optional.empty(), Optional.empty(), 1, "old", "", own.workplace(), Set.of(), false, false));

        assertEquals(List.of(), store.alive());
    }

    @Test
    void deletesTheFileOfAKilledBuildAtOnce() throws Exception {
        Process process = new ProcessBuilder("sleep", "60").start();
        Ticket ticket = ticketOf(process.toHandle()).started(Instant.now());
        store.save(ticket);
        store.clean(Instant.now().plus(Duration.ofDays(2)));
        assertEquals(List.of(ticket), store.alive());

        process.destroyForcibly().waitFor();

        store.clean(Instant.now());
        assertEquals(List.of(), PropertyFiles.list(home.resolve("builds")));
    }

    @Test
    void aWaitingBuildThatWasKilledKeepsItsPlaceForAWhile() throws Exception {
        Process process = new ProcessBuilder("sleep", "60").start();
        Ticket ticket = ticketOf(process.toHandle());
        store.save(ticket);
        Ticket again = ticketOf(ProcessHandle.current());
        assertEquals(Optional.empty(), store.placeOf(again, Instant.now()));

        process.destroyForcibly().waitFor();

        store.clean(Instant.now());
        assertEquals(List.of(), store.alive());
        assertEquals(Optional.of(ticket), store.placeOf(again, Instant.now()));
        assertEquals(Optional.empty(), store.placeOf(inside(again), Instant.now()));
        Instant later = Instant.now().plus(TicketStore.PLACE_KEPT);
        assertEquals(Optional.empty(), store.placeOf(again, later));
        store.clean(later);
        assertEquals(List.of(), PropertyFiles.list(home.resolve("builds")));
    }

    @Test
    void keepsTheFileOfASandboxForADay() throws IOException {
        Ticket ticket = ticketOf(ProcessHandle.current());
        new TicketStore(home, "1").save(ticket);

        store.clean(Instant.now().plus(Duration.ofHours(1)));
        assertEquals(1, PropertyFiles.list(home.resolve("builds")).size());

        store.clean(Instant.now().plus(Duration.ofDays(2)));
        assertEquals(List.of(), PropertyFiles.list(home.resolve("builds")));
    }

    @Test
    void doesNotWaitForeverForALockThatAnotherProcessHolds() throws Exception {
        TicketStore impatient = new TicketStore(home, "1", Duration.ofMillis(200));

        assertThrows(IOException.class, () -> store.exclusively(() -> hold(impatient)));

        assertEquals("free again", impatient.exclusively(() -> "free again"));
    }

    private static String hold(TicketStore second) throws IOException {
        try {
            return second.exclusively(() -> "both have the lock");
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void anOddFileDoesNotStopTheOthers() throws IOException {
        Ticket ticket = ticketOf(ProcessHandle.current());
        store.save(ticket);
        Path builds = home.resolve("builds");
        String prefix = ProcessTable.namespace() + "-";
        Files.write(builds.resolve(prefix + "1.properties"), new byte[] {'p', 'i', 'd', '=', (byte) 0xe7, 0});
        Files.writeString(builds.resolve(prefix + "2.properties"), "pid=\\u00zz");
        Files.createDirectories(builds.resolve(prefix + "3.properties/full"));

        assertEquals(List.of(ticket), store.alive());
        store.clean(Instant.now().plus(Duration.ofDays(2)));
        assertEquals(List.of(ticket), store.alive());
    }

    @Test
    void buildsInASandboxKeepTicketsOfTheirOwn() throws IOException {
        Ticket ticket = ticketOf(ProcessHandle.current());
        TicketStore sandbox = new TicketStore(home, "1");
        store.save(ticket);
        sandbox.save(ticket.started(Instant.now()));

        assertEquals(List.of(ticket), store.alive());

        sandbox.remove(ticket);
        assertEquals(List.of(ticket), store.alive());
    }

    @Test
    void aCommandAndTheMavenInsideItCanBeOneProcess() throws IOException {
        Ticket command = ticketOf(ProcessHandle.current());
        Ticket maven = inside(command);
        store.save(command);
        store.save(maven);
        assertEquals(Set.of(command, maven), Set.copyOf(store.alive()));

        store.remove(maven);
        assertEquals(List.of(command), store.alive());
    }

    @Test
    void ignoresADamagedFile() throws IOException {
        Files.createDirectories(home.resolve("builds"));
        Files.writeString(
                home.resolve("builds").resolve(ProcessTable.namespace() + "-12.properties"), "pid=not a number");

        assertEquals(List.of(), store.alive());
        store.clean(Instant.now().plus(Duration.ofDays(2)));
        assertEquals(List.of(), PropertyFiles.list(home.resolve("builds")));
    }

    @Test
    void recognizesAProcessStartedByABuild() throws Exception {
        Process child = new ProcessBuilder("sleep", "60").start();
        try {
            assertEquals(List.of(), store.enclosing(child.toHandle()));

            Ticket ticket = ticketOf(ProcessHandle.current()).started(Instant.now());
            store.save(ticket);

            assertEquals(List.of(ticket), store.enclosing(child.toHandle()));
            assertEquals(List.of(ticket), store.enclosing(ProcessHandle.current()));
        } finally {
            child.destroyForcibly();
        }
    }

    private static Ticket inside(Ticket command) {
        return new Ticket(
                command.pid(),
                command.processStart(),
                command.kind(),
                command.queuedAt(),
                Duration.ZERO,
                Optional.empty(),
                Optional.empty(),
                0,
                "sample",
                "",
                command.workplace(),
                command.outputs(),
                false,
                true);
    }

    private static Ticket ticketOf(ProcessHandle process) {
        return new Ticket(
                process.pid(),
                ProcessTable.start(process.pid()).orElseThrow(),
                "kind",
                Instant.parse("2026-12-28T12:00:00Z"),
                Duration.ZERO,
                Optional.empty(),
                Optional.empty(),
                100,
                "sample",
                "codex",
                new Workplace("/work/sample", "main"),
                Set.of("/work/sample"),
                false,
                false);
    }
}

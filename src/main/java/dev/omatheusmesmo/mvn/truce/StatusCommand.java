package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Shows the queue without starting a build: {@code java -jar mvn-truce.jar}. */
public final class StatusCommand {

    private StatusCommand() {
    }

    public static void main(String[] arguments) throws IOException {
        print(TruceHome.directory(), new LinuxMemory(), System.out);
    }

    static void print(Path home, LinuxMemory memory, PrintStream out) throws IOException {
        Optional<MemorySnapshot> snapshot = memory.snapshot();
        out.println(snapshot.map(now -> "memory: " + Megabytes.format(now.available()) + " available of "
                        + Megabytes.format(now.total()))
                .orElse("memory: not known on this system"));
        List<Ticket> tickets = new TicketStore(home).alive().stream().sorted(Ticket.QUEUE).toList();
        if (tickets.isEmpty()) {
            out.println("builds: none");
        }
        for (Ticket ticket : tickets) {
            out.println((ticket.running() ? "running: " : "waiting: ") + ticket.label()
                    + ", pid " + ticket.pid()
                    + ", queued " + Messages.format(Duration.between(ticket.queuedAt(), Instant.now())) + " ago"
                    + ", expected " + Megabytes.format(ticket.estimate())
                    + ", using " + Megabytes.format(memory.treeUsage(ticket.pid())));
        }
    }
}

package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/** Shows the queue without starting a build: {@code java -jar mvn-truce.jar [--json]}. */
public final class StatusCommand {

    private StatusCommand() {
    }

    public static void main(String[] arguments) throws IOException {
        print(TruceHome.directory(), new LinuxMemory(), List.of(arguments).contains("--json"), System.out);
    }

    static void print(Path home, LinuxMemory memory, boolean json, PrintStream out) throws IOException {
        Optional<MemorySnapshot> snapshot = memory.snapshot();
        List<Ticket> tickets = new TicketStore(home).alive().stream().sorted(Ticket.QUEUE).toList();
        out.println(json ? json(snapshot, tickets, memory) : text(snapshot, tickets, memory));
    }

    private static String text(Optional<MemorySnapshot> snapshot, List<Ticket> tickets, LinuxMemory memory) {
        String host = snapshot.map(now -> "memory: " + Megabytes.format(now.available()) + " available of "
                        + Megabytes.format(now.total()))
                .orElse("memory: not known on this system");
        if (tickets.isEmpty()) {
            return host + System.lineSeparator() + "builds: none";
        }
        return tickets.stream()
                .map(ticket -> (ticket.running() ? "running: " : "waiting: ") + ticket.label()
                        + ", pid " + ticket.pid()
                        + ", queued " + Messages.format(Duration.between(ticket.queuedAt(), Instant.now())) + " ago"
                        + ", expected " + Megabytes.format(ticket.estimate())
                        + ", using " + Megabytes.format(memory.treeUsage(ticket.pid())))
                .collect(Collectors.joining(System.lineSeparator(), host + System.lineSeparator(), ""));
    }

    private static String json(Optional<MemorySnapshot> snapshot, List<Ticket> tickets, LinuxMemory memory) {
        String host = snapshot.map(now -> "\"total_mb\":" + now.total() + ",\"available_mb\":" + now.available() + ",")
                .orElse("");
        return tickets.stream()
                .map(ticket -> "{\"state\":" + quoted(ticket.running() ? "running" : "waiting")
                        + ",\"project\":" + quoted(ticket.project())
                        + ",\"directory\":" + quoted(ticket.workplace().directory())
                        + ",\"branch\":" + quoted(ticket.workplace().branch())
                        + ",\"agent\":" + quoted(ticket.agent())
                        + ",\"pid\":" + ticket.pid()
                        + ",\"queued_at\":" + quoted(ticket.queuedAt().toString())
                        + ",\"expected_mb\":" + ticket.estimate()
                        + ",\"used_mb\":" + memory.treeUsage(ticket.pid()) + "}")
                .collect(Collectors.joining(",", "{" + host + "\"builds\":[", "]}"));
    }

    /** Only ASCII, so the output is the same with every locale. */
    private static String quoted(String text) {
        StringBuilder result = new StringBuilder("\"");
        text.chars().forEach(character -> {
            if (character == '"' || character == '\\' || character < ' ' || character > '~') {
                result.append(String.format("\\u%04x", character));
            } else {
                result.append((char) character);
            }
        });
        return result.append('"').toString();
    }
}

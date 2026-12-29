package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StatusCommandTest {

    @TempDir
    Path home;

    @Test
    void showsWhereEachBuildRuns() throws IOException {
        saveOwnTicket();

        assertTrue(print(false).contains("running: shop in shop-fix on fix/\"cart\" (codex), pid "), print(false));
    }

    @Test
    void escapesTextInJson() throws IOException {
        saveOwnTicket();

        String json = print(true);

        assertTrue(json.contains("\"builds\":[{\"state\":\"running\",\"waiting_for\":null,\"project\":\"shop\""), json);
        assertTrue(json.contains("\"branch\":\"fix/\\u0022cart\\u0022\""), json);
        assertTrue(json.contains("\"directory\":\"/work/a\\u00e7a\\u00ed/shop-fix\""), json);
    }

    @Test
    void showsTheSharedLimitAndWhyABuildWaits() throws IOException {
        Ticket ticket = ownTicket(Optional.empty()).waiting("directory", Duration.ZERO);
        new TicketStore(home).save(ticket);

        assertTrue(print(true).contains("\"shared_limit_mb\":null,"), print(true));
        String json = print(true, OptionalLong.of(28_301));
        assertTrue(json.contains("\"shared_limit_mb\":28301,"), json);
        assertTrue(json.contains("\"state\":\"waiting\",\"waiting_for\":\"directory\""), json);
        String text = print(false, OptionalLong.of(28_301));
        assertTrue(text.contains(", limit for all builds 27.6 GB"), text);
        assertTrue(text.contains("waiting for directory: shop"), text);
    }

    private void saveOwnTicket() throws IOException {
        new TicketStore(home).save(ownTicket(Optional.of(Instant.now())));
    }

    private static Ticket ownTicket(Optional<Instant> startedAt) {
        ProcessHandle process = ProcessHandle.current();
        return new Ticket(
                process.pid(),
                ProcessTable.start(process.pid()).orElseThrow(),
                "kind",
                Instant.now(),
                Duration.ZERO,
                startedAt,
                Optional.empty(),
                2_000,
                "shop",
                "codex",
                new Workplace("/work/a\u00e7a\u00ed/shop-fix", "fix/\"cart\""),
                Set.of(),
                false,
                false,
                Ticket.Seen.NOTHING);
    }

    private String print(boolean json) throws IOException {
        return print(json, OptionalLong.empty());
    }

    private String print(boolean json, OptionalLong limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        StatusCommand.print(home, new LinuxMemory(), limit, json, new PrintStream(output, true, StandardCharsets.UTF_8));
        return output.toString(StandardCharsets.UTF_8);
    }
}

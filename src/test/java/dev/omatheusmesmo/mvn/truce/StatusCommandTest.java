package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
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

        assertTrue(json.contains("\"builds\":[{\"state\":\"running\",\"project\":\"shop\""), json);
        assertTrue(json.contains("\"branch\":\"fix/\\u0022cart\\u0022\""), json);
        assertTrue(json.contains("\"directory\":\"/work/a\\u00e7a\\u00ed/shop-fix\""), json);
    }

    private void saveOwnTicket() throws IOException {
        ProcessHandle process = ProcessHandle.current();
        new TicketStore(home).save(new Ticket(
                process.pid(),
                ProcessTable.start(process.pid()).orElseThrow(),
                Instant.now(),
                Optional.of(Instant.now()),
                2_000,
                "shop",
                "codex",
                new Workplace("/work/a\u00e7a\u00ed/shop-fix", "fix/\"cart\""),
                Set.of(),
                false,
                false));
    }

    private String print(boolean json) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        StatusCommand.print(home, new LinuxMemory(), json, new PrintStream(output, true, StandardCharsets.UTF_8));
        return output.toString(StandardCharsets.UTF_8);
    }
}

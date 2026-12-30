package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class StatsCommandTest {

    private static final Instant NOW = Instant.parse("2026-12-29T15:00:00Z");

    @TempDir
    Path home;

    @Test
    void sumsUpTheBuilds() throws IOException {
        addBuilds();

        assertEquals("""
                last 7 days: 4 builds, and 1 development mode
                ended: 1 failed, 1 stopped, 2 succeeded
                started: 1 by codex, 3 by hand
                waited: 1 (1 memory), at most 48 s, 48 s in total
                waited although there was room for what they used: 0
                started without room: 1
                used more than they asked for: 1
                together: at most 2 at once, more than one during 1 min of 4 min

                project                          builds  failed  waited  longest wait  median time      peak
                shop                                  3       1       1          48 s        2 min    3.2 GB
                tools                                 1       1       0             -            -         -
                """, print("--days", "7"));
    }

    @Test
    void picksOneProjectAndTheDays() throws IOException {
        addBuilds();

        assertTrue(print("--project", "tools").startsWith("last 7 days: 1 build\n"), print("--project", "tools"));
        assertTrue(print("--days", "30").startsWith("last 30 days: 5 builds, "), print("--days", "30"));
        assertEquals("last 1 day: 0 builds\n", print("--days", "1", "--project", "nix"));
    }

    @Test
    void writesTheSameAsJson() throws IOException {
        addBuilds();

        assertEquals(
                "{\"days\":7,\"development_modes\":1,\"builds\":4,\"ended\":{\"failed\":1,\"stopped\":1,\"succeeded\":2},"
                        + "\"started_by\":{\"codex\":1,\"person\":3},\"waited\":1,\"waited_for\":{\"memory\":1},"
                        + "\"longest_wait_s\":48,\"all_waits_s\":48,\"waited_in_vain\":0,\"waits_in_vain_s\":0,\"started_without_room\":1,\"above_estimate\":1,\"median_s\":120,"
                        + "\"peak_mb\":3260,\"most_at_once\":2,\"busy_s\":240,\"several_at_once_s\":60,\"projects\":["
                        + "{\"project\":\"shop\",\"builds\":3,\"ended\":{\"failed\":1,\"succeeded\":2},"
                        + "\"started_by\":{\"codex\":1,\"person\":2},\"waited\":1,\"waited_for\":{\"memory\":1},"
                        + "\"longest_wait_s\":48,\"all_waits_s\":48,\"waited_in_vain\":0,\"waits_in_vain_s\":0,\"started_without_room\":1,\"above_estimate\":1,\"median_s\":120,"
                        + "\"peak_mb\":3260},"
                        + "{\"project\":\"tools\",\"builds\":1,\"ended\":{\"stopped\":1},\"started_by\":{\"person\":1},"
                        + "\"waited\":0,\"waited_for\":{},\"longest_wait_s\":0,\"all_waits_s\":0,\"waited_in_vain\":0,\"waits_in_vain_s\":0,\"started_without_room\":0,"
                        + "\"above_estimate\":0,\"median_s\":null,\"peak_mb\":0}]}\n",
                print("--json"));
    }

    @Test
    void countsTheWaitsThatOnlyAWrongEstimateCaused() throws IOException {
        waited("memory", 100, 1_500, 1_400, BuildLog.End.SUCCEEDED);
        waited("memory", 50, 1_500, 1_500, BuildLog.End.SUCCEEDED);
        waited("memory", 40, 1_500, 1_501, BuildLog.End.SUCCEEDED);
        waited("memory", 30, 1_500, 1_400, BuildLog.End.FAILED);
        waited("memory", 20, 1_500, 0, BuildLog.End.SUCCEEDED);
        waited("directory", 10, 1_500, 1_400, BuildLog.End.SUCCEEDED);
        waited("turn", 10, 1_500, 1_400, BuildLog.End.SUCCEEDED);
        waited("memory", 0, 1_500, 1_400, BuildLog.End.SUCCEEDED);

        assertTrue(print().contains("at most 1 min 40 s, 4 min 20 s in total\n"), print());
        assertTrue(print().contains("room for what they used: 2, 2 min 30 s in total\n"), print());
        assertTrue(print("--json").contains(",\"waited_in_vain\":2,\"waits_in_vain_s\":150,"), print("--json"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"--days", "--days 0", "--days 61", "--days x", "--project", "--jsn", "shop"})
    void refusesWhatItDoesNotKnow(String arguments) {
        assertEquals(Optional.empty(), StatsCommand.Request.parse(List.of(arguments.split(" "))));
    }

    private void waited(String waitedFor, long seconds, long free, long peak, BuildLog.End end) {
        new BuildLog(home)
                .add(
                        new BuildLog.Entry(
                                NOW.minusSeconds(60),
                                Optional.of(Duration.ofSeconds(30)),
                                "shop",
                                "",
                                false,
                                Duration.ofSeconds(seconds),
                                waitedFor,
                                Optional.of(free),
                                false,
                                2_048,
                                peak,
                                end),
                        NOW);
    }

    /** The first two run together for one minute, and the third starts when the second ends. */
    private void addBuilds() {
        Instant start = NOW.minus(Duration.ofHours(2));
        add(start, 120, "shop", "codex", 48, "memory", 2048, 3260, BuildLog.End.FAILED);
        add(start.plusSeconds(60), 120, "shop", "", 0, "", 2048, 1024, BuildLog.End.SUCCEEDED);
        add(start.plusSeconds(180), 60, "shop", "", 0, "", 2048, 1024, BuildLog.End.SUCCEEDED);
        add(start.plusSeconds(180), 0, "tools", "", 0, "", 2048, 0, BuildLog.End.STOPPED);
        add(NOW.minus(Duration.ofDays(20)), 60, "shop", "", 0, "", 2048, 1024, BuildLog.End.SUCCEEDED);
        new BuildLog(home)
                .add(
                        new BuildLog.Entry(
                                start, Optional.of(Duration.ofHours(1)), "shop", "", true, Duration.ZERO, "", Optional.empty(),
                                false, 1, 9,
                                BuildLog.End.SUCCEEDED),
                        NOW);
    }

    private void add(
            Instant started,
            long seconds,
            String project,
            String agent,
            long waited,
            String waitedFor,
            long asked,
            long peak,
            BuildLog.End end) {
        new BuildLog(home)
                .add(
                        new BuildLog.Entry(
                                started,
                                seconds == 0 ? Optional.empty() : Optional.of(Duration.ofSeconds(seconds)),
                                project,
                                agent,
                                false,
                                Duration.ofSeconds(waited),
                                waitedFor,
                                Optional.empty(),
                                waited > 0,
                                asked,
                                peak,
                                end),
                        started);
    }

    private String print(String... arguments) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        StatsCommand.print(
                home,
                StatsCommand.Request.parse(List.of(arguments)).orElseThrow(),
                NOW,
                new PrintStream(output, true, StandardCharsets.UTF_8));
        return output.toString(StandardCharsets.UTF_8);
    }
}

package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BuildLogTest {

    private static final Instant NOW = Instant.parse("2026-12-29T15:00:00Z");

    @TempDir
    Path home;

    @Test
    void givesBackWhatItWasTold() throws IOException {
        BuildLog log = new BuildLog(home);
        BuildLog.Entry known = entry(NOW.minusSeconds(90), Optional.of(Duration.ofMillis(90_500)));
        BuildLog.Entry endNotSeen = entry(NOW.minusSeconds(60), Optional.empty());

        log.add(endNotSeen, NOW);
        log.add(known, NOW);

        assertEquals(List.of(known, endNotSeen), log.since(NOW.minusSeconds(3600)));
        assertEquals(List.of(endNotSeen), log.since(NOW.minusSeconds(70)));
    }

    @Test
    void keepsANameWithControlCharactersInOneLine() throws IOException {
        BuildLog log = new BuildLog(home);
        BuildLog.Entry entry = new BuildLog.Entry(
                NOW, Optional.empty(), "a\tend=FAILED\nb", "", false, Duration.ZERO, "", Optional.empty(), false, 1, 1, BuildLog.End.SUCCEEDED);

        log.add(entry, NOW);

        List<BuildLog.Entry> read = log.since(NOW);
        assertEquals(1, read.size());
        assertEquals("a end=FAILED b", read.get(0).project());
        assertEquals(BuildLog.End.SUCCEEDED, read.get(0).end());
    }

    @Test
    void readsTheLinesOfAnOlderVersion() {
        BuildLog.Entry entry = entry(NOW, Optional.empty());

        BuildLog.Entry read = BuildLog.Entry.from(entry.toLine().replace("\tfree-mb=-120", "")).orElseThrow();

        assertEquals(Optional.empty(), read.free());
        assertEquals(entry.waited(), read.waited());
    }

    @Test
    void ignoresWhatItDoesNotUnderstand() throws IOException {
        BuildLog log = new BuildLog(home);
        BuildLog.Entry entry = entry(NOW, Optional.empty());
        log.add(entry, NOW);
        Path file = home.resolve("history/2026-12-29.log");
        Files.writeString(
                file,
                "\nstarted=soon\tend=FAILED\nstarted=" + NOW + "\tend=EXPLODED\n" + entry.toLine() + "\tnew=field\n",
                StandardOpenOption.APPEND);
        Files.write(file, new byte[] {(byte) 0xff, '\n'}, StandardOpenOption.APPEND);
        Files.writeString(home.resolve("history/notes.txt"), "mine");

        assertEquals(List.of(entry, entry), log.since(NOW));
    }

    @Test
    void deletesOldDaysOnTheFirstBuildOfADay() throws IOException {
        BuildLog log = new BuildLog(home);
        Instant old = NOW.minus(Duration.ofDays(BuildLog.DAYS_KEPT + 1));
        log.add(entry(old, Optional.empty()), old);
        log.add(entry(old, Optional.empty()), NOW.minus(Duration.ofDays(BuildLog.DAYS_KEPT)));
        Files.writeString(home.resolve("history/notes.txt"), "mine");

        log.add(entry(NOW, Optional.empty()), NOW);

        assertFalse(Files.exists(home.resolve("history/2026-10-29.log")));
        assertTrue(Files.exists(home.resolve("history/2026-10-30.log")));
        assertTrue(Files.exists(home.resolve("history/notes.txt")));
    }

    @Test
    void buildsThatEndTogetherDoNotMixTheirLines() throws IOException {
        IntStream.range(0, 500).parallel().forEach(number -> new BuildLog(home)
                .add(entry(NOW.plusSeconds(number), Optional.of(Duration.ofSeconds(number))), NOW));

        assertEquals(500, new BuildLog(home).since(NOW).size());
    }

    @Test
    void aHomeThatCannotBeWrittenIsNoProblem() throws IOException {
        Files.writeString(home.resolve("history"), "a file in the way");
        BuildLog log = new BuildLog(home);

        log.add(entry(NOW, Optional.empty()), NOW);

        assertEquals(List.of(), log.since(NOW));
    }

    @Test
    void aTicketTellsWhetherItsBuildHadStarted() {
        Ticket waiting = new Ticket(
                        1,
                        0,
                        "kind",
                        NOW,
                        Duration.ZERO,
                        Optional.empty(),
                        Optional.empty(),
                        2_048,
                        "shop",
                        "codex",
                        new Workplace("/work/shop", ""),
                        Set.of(),
                        false,
                        false,
                        Ticket.Seen.NOTHING)
                .waiting("memory", Duration.ofMinutes(9));

        BuildLog.Entry left = BuildLog.Entry.found(waiting);

        assertEquals(BuildLog.End.LEFT_THE_QUEUE, left.end());
        assertEquals("memory", left.waitedFor());
        assertEquals(Duration.ofMinutes(9), left.waited());
        assertEquals(BuildLog.End.STOPPED, BuildLog.Entry.found(waiting.started(NOW)).end());
    }

    private static BuildLog.Entry entry(Instant started, Optional<Duration> took) {
        return new BuildLog.Entry(
                started,
                took,
                "shop",
                "codex",
                false,
                Duration.ofSeconds(48),
                "memory",
                Optional.of(-120L),
                true,
                2048,
                3260,
                BuildLog.End.FAILED);
    }
}

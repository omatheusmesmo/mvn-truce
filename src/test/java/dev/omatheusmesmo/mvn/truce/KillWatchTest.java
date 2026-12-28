package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.OptionalLong;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KillWatchTest {

    @TempDir
    Path shared;

    private Path group;
    private KillWatch watch;

    @BeforeEach
    void anotherBuildReachedTheSharedLimitBefore() throws IOException {
        group = Files.createDirectories(shared.resolve("build.scope"));
        count(shared, 1, 0);
        count(group, 0, 0);
        watch = new KillWatch(new LinuxMemory(), group, 28_000, OptionalLong.of(600));
    }

    @Test
    void seesNothingWhileNoProcessWasEnded() {
        assertEquals(Optional.empty(), watch.kills());
    }

    @Test
    void theBuildReachedItsOwnLimit() throws IOException {
        count(group, 1, 1);

        assertEquals(kills(1, KillWatch.Reason.OWN_LIMIT, 600), watch.kills());
    }

    @Test
    void theBuildsTogetherReachedTheSharedLimit() throws IOException {
        count(shared, 2, 0);
        count(group, 0, 2);

        assertEquals(kills(2, KillWatch.Reason.SHARED_LIMIT, 28_000), watch.kills());
    }

    @Test
    void noLimitWasReachedWhenTheComputerHadNoMemoryLeft() throws IOException {
        count(group, 0, 1);

        assertEquals(kills(1, KillWatch.Reason.COMPUTER, 28_000), watch.kills());
    }

    @Test
    void remembersTheCountAfterTheGroupIsGone() throws IOException {
        count(group, 1, 1);
        watch.kills();
        Files.delete(group.resolve("memory.events"));

        assertEquals(kills(1, KillWatch.Reason.OWN_LIMIT, 600), watch.kills());
    }

    private static Optional<KillWatch.Kills> kills(long count, KillWatch.Reason reason, long limit) {
        return Optional.of(new KillWatch.Kills(count, reason, limit));
    }

    private static void count(Path directory, long outOfMemory, long killed) throws IOException {
        Files.writeString(directory.resolve("memory.events.local"), "max 9\noom " + outOfMemory + "\n");
        Files.writeString(directory.resolve("memory.events"), "max 9\noom 7\noom_kill " + killed + "\n");
    }
}

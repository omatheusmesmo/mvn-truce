package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Path;
import java.util.OptionalLong;
import java.util.Properties;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PeakHistoryTest {

    private static final BuildKind TESTS = new BuildKind("acme:shop", "goals=[verify] tests=all", true, false);
    private static final BuildKind COMPILE = new BuildKind("acme:shop", "goals=[compile] tests=all", false, false);
    private static final BuildKind ONE_TEST = new BuildKind("acme:shop", "goals=[verify] tests=some", true, false);

    @TempDir
    Path home;

    private PeakHistory history;

    @BeforeEach
    void create() {
        history = new PeakHistory(home);
    }

    @Test
    void knowsNothingAboutANewProject() throws IOException {
        history.record(TESTS, 3_000, 2_000, false);

        assertEquals(OptionalLong.empty(), history.estimate(new BuildKind("acme:other", "goals=[verify]", true, false)));
    }

    @Test
    void prefersTheSameKindOfBuildOverTheLargestOfTheProject() throws IOException {
        history.record(TESTS, 3_000, 2_000, false);

        assertEquals(OptionalLong.of(3_000), history.estimate(ONE_TEST));
        history.record(ONE_TEST, 900, 2_000, false);
        assertEquals(OptionalLong.of(900), history.estimate(ONE_TEST));
    }

    @Test
    void theTestsOfAProjectSayNothingAboutItsCompilation() throws IOException {
        history.record(TESTS, 3_000, 2_000, false);

        assertEquals(OptionalLong.empty(), history.estimate(COMPILE));
    }

    @Test
    void aDevelopmentModeSaysNothingAboutOtherBuilds() throws IOException {
        BuildKind development = new BuildKind("acme:shop", "goals=[quarkus:dev] tests=all", false, true);
        history.record(development, 14_600, 2_000, false);

        assertEquals(OptionalLong.empty(), history.estimate(COMPILE));
        assertEquals(OptionalLong.of(14_600), history.estimate(development));
    }

    /** Written before the files said whether the build was a development mode. */
    @Test
    void anOldFileCountsOnlyForItsOwnKind() throws IOException {
        history.record(ONE_TEST, 9_000, 2_000, false);
        Path file = PropertyFiles.list(home.resolve("peaks")).get(0);
        Properties old = PropertyFiles.read(file);
        old.remove("long-running");
        PropertyFiles.write(file, old);

        assertEquals(OptionalLong.empty(), history.estimate(TESTS));
        assertEquals(OptionalLong.of(9_000), history.estimate(ONE_TEST));
    }

    @Test
    void forgetsAPeakThatRecentBuildsDidNotReach() throws IOException {
        history.record(TESTS, 5_000, 2_000, false);
        for (int build = 0; build < 5; build++) {
            history.record(TESTS, 2_000, 2_000, false);
        }

        assertEquals(OptionalLong.of(2_000), history.estimate(TESTS));
    }

    @Test
    void aFailedBuildCanOnlyRaiseTheEstimate() throws IOException {
        history.record(TESTS, 3_000, 2_000, false);
        for (int build = 0; build < 5; build++) {
            history.record(TESTS, 100, 2_000, true);
        }
        assertEquals(OptionalLong.of(3_000), history.estimate(TESTS));

        history.record(TESTS, 6_000, 2_000, true);
        assertEquals(OptionalLong.of(6_000), history.estimate(TESTS));
    }

    @Test
    void aFirstBuildThatFailsEarlyTeachesNothing() throws IOException {
        history.record(TESTS, 300, 2_000, true);

        assertEquals(OptionalLong.empty(), history.estimate(TESTS));
    }
}

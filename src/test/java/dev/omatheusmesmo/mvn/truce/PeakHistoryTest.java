package dev.omatheusmesmo.mvn.truce;

import static dev.omatheusmesmo.mvn.truce.PeakHistory.Outcome.FAILED;
import static dev.omatheusmesmo.mvn.truce.PeakHistory.Outcome.OUT_OF_MEMORY;
import static dev.omatheusmesmo.mvn.truce.PeakHistory.Outcome.SUCCEEDED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Properties;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PeakHistoryTest {

    private static final BuildKind TESTS = kind("goals=[verify] tests=all/all", true);
    private static final BuildKind COMPILE = kind("goals=[compile] tests=all/all", false);
    private static final BuildKind ONE_TEST = kind("goals=[verify] tests=one/all", true);
    private static final long HIGHEST_RAISE = 14_000;

    @TempDir
    Path home;

    private PeakHistory history;

    @BeforeEach
    void create() {
        history = new PeakHistory(home, HIGHEST_RAISE);
    }

    @Test
    void knowsNothingAboutANewProject() throws IOException {
        succeed(TESTS, 3_000);

        assertEquals(OptionalLong.empty(), history.estimate(new BuildKind("acme:other", 10, "goals=[verify]", true, false)));
    }

    @Test
    void prefersTheSameKindOfBuildOverOthersOfTheProject() throws IOException {
        succeed(TESTS, 3_000);

        assertEquals(OptionalLong.of(3_750), history.estimate(ONE_TEST));
        succeed(ONE_TEST, 900);
        assertEquals(OptionalLong.of(900), history.estimate(ONE_TEST));
    }

    @Test
    void aNewKindLooksFirstAtBuildsThatAlsoRunSelectedOrAllTests() throws IOException {
        BuildKind pattern = kind("goals=[test] tests=pattern/all", true);
        BuildKind allTests = kind("goals=[test] tests=all/all", true);

        succeed(ONE_TEST, 900);
        assertEquals(OptionalLong.of(1_125), history.estimate(allTests), "better than nothing");

        succeed(TESTS, 7_800);
        assertEquals(OptionalLong.of(1_125), history.estimate(pattern));
        assertEquals(OptionalLong.of(9_750), history.estimate(allTests));
    }

    @Test
    void oneLargeBuildDoesNotDecideWhatANewKindAsksFor() throws IOException {
        long[] peaks = {1_400, 7_600, 1_800, 1_200, 2_000, 1_600, 2_400, 1_900};
        for (int build = 0; build < peaks.length; build++) {
            succeed(kind("goals=[test] modules=[module-" + build + "] tests=one/all", true), peaks[build]);
        }

        assertEquals(OptionalLong.of(3_000), history.estimate(ONE_TEST));
    }

    @Test
    void theLargestOfAFewBuildsCounts() throws IOException {
        succeed(kind("goals=[test] modules=[a] tests=one/all", true), 1_000);
        succeed(kind("goals=[test] modules=[b] tests=one/all", true), 4_000);
        succeed(kind("goals=[test] modules=[c] tests=one/all", true), 1_200);

        assertEquals(OptionalLong.of(5_000), history.estimate(ONE_TEST));
    }

    @Test
    void theMarginOfANewKindEndsWhereTwoSuchBuildsNoLongerFit() throws IOException {
        succeed(TESTS, 13_000);
        assertEquals(OptionalLong.of(HIGHEST_RAISE), history.estimate(ONE_TEST));

        succeed(TESTS, 20_000);
        assertEquals(OptionalLong.of(20_000), history.estimate(ONE_TEST), "never less than what was seen");
    }

    @Test
    void aNewKindDoesNotAskForMoreThanItsHeapAllows() throws IOException {
        succeed(kind("goals=[checkstyle:check] tests=all/all maven=[] properties={}", false), 6_000);

        assertEquals(
                OptionalLong.of(1_500 + 512),
                history.estimate(kind("goals=[checkstyle:check] tests=all/all maven=[-Xmx1500m] properties={}", false)));
        assertEquals(
                OptionalLong.of(7_500),
                history.estimate(kind("goals=[checkstyle:check] tests=all/all maven=[-Xmx8g] properties={}", false)));
        assertEquals(
                OptionalLong.of(7_500),
                history.estimate(kind("goals=[package] tests=none maven=[-Xmx1500m] properties={}", false)));
    }

    @Test
    void theTestsOfAProjectSayNothingAboutItsCompilation() throws IOException {
        succeed(TESTS, 3_000);

        assertEquals(OptionalLong.empty(), history.estimate(COMPILE));
    }

    @Test
    void aDevelopmentModeSaysNothingAboutOtherBuilds() throws IOException {
        BuildKind development = new BuildKind("acme:shop", 10, "goals=[quarkus:dev] tests=all", false, true);
        succeed(development, 14_600);

        assertEquals(OptionalLong.empty(), history.estimate(COMPILE));
        assertEquals(OptionalLong.of(14_600), history.estimate(development));
    }

    /** Written before the files said whether the build was a development mode. */
    @Test
    void anOldFileCountsOnlyForItsOwnKind() throws IOException {
        succeed(ONE_TEST, 9_000);
        Path file = PropertyFiles.list(home.resolve("peaks")).get(0);
        Properties old = PropertyFiles.read(file);
        old.remove("long-running");
        PropertyFiles.write(file, old);

        assertEquals(OptionalLong.empty(), history.estimate(TESTS));
        assertEquals(OptionalLong.of(9_000), history.estimate(ONE_TEST));
    }

    @Test
    void anUnusualBuildCountsLessWithEachBuildAfterIt() throws IOException {
        succeed(TESTS, 8_000);
        List<Long> estimates = new ArrayList<>();
        for (int build = 0; build < 6; build++) {
            estimates.add(history.estimate(TESTS).orElseThrow());
            succeed(TESTS, 2_000);
        }

        assertEquals(List.of(8_000L, 6_000L, 4_500L, 3_375L, 2_531L, 2_000L), estimates);
    }

    @Test
    void aBuildThatFailedEarlyDoesNotLowerTheEstimate() throws IOException {
        succeed(TESTS, 3_000);
        for (int build = 0; build < 5; build++) {
            history.record(TESTS, FAILED, recording(100, "core compiler:compile"), 3_000);
        }
        assertEquals(OptionalLong.of(3_000), history.estimate(TESTS));

        history.record(TESTS, FAILED, recording(6_000, "core compiler:compile"), 3_000);
        assertEquals(OptionalLong.of(6_000), history.estimate(TESTS));
    }

    /** Most failures are tests, and by then the build has used what it needs. */
    @Test
    void aBuildThatFailedInItsLargestStepCountsLikeAnyOther() throws IOException {
        succeed(TESTS, 8_000);
        for (int build = 0; build < 5; build++) {
            history.record(TESTS, FAILED, recording(2_000, "core surefire:test"), 8_000);
        }

        assertEquals(OptionalLong.of(2_000), history.estimate(TESTS));
    }

    @Test
    void aFirstBuildThatFailsEarlyTeachesNothing() throws IOException {
        history.record(TESTS, FAILED, recording(300, "core compiler:compile"), 2_000);

        assertEquals(OptionalLong.empty(), history.estimate(TESTS));
    }

    @Test
    void afterALackOfMemoryTheNextBuildAsksForMoreThanTheLastOne() throws IOException {
        succeed(TESTS, 3_000);

        history.record(TESTS, OUT_OF_MEMORY, recording(1_200, "core surefire:test"), 3_000);
        assertEquals(OptionalLong.of(4_500), history.estimate(TESTS));

        history.record(TESTS, OUT_OF_MEMORY, recording(5_000, "core surefire:test"), 4_500);
        assertEquals(OptionalLong.of(7_500), history.estimate(TESTS));

        succeed(TESTS, 2_800);
        assertEquals(OptionalLong.of(2_800), history.estimate(TESTS), "one that succeeds is a better source");
    }

    @Test
    void theRaiseEndsWhereTwoSuchBuildsNoLongerFit() throws IOException {
        history.record(TESTS, OUT_OF_MEMORY, recording(12_000, ""), 2_000);
        assertEquals(OptionalLong.of(HIGHEST_RAISE), history.estimate(TESTS));

        history.record(TESTS, OUT_OF_MEMORY, recording(20_000, ""), HIGHEST_RAISE);
        assertEquals(OptionalLong.of(20_000), history.estimate(TESTS), "never less than what was seen");
    }

    @Test
    void aBuildThatWasKilledStillTeachesWhatItUsed() throws IOException {
        history.begin(TESTS, Instant.now());
        history.learnFrom(killed(new Ticket.Seen(4_000, 7)), 7);
        assertEquals(OptionalLong.of(4_000), history.estimate(TESTS));

        history.learnFrom(killed(new Ticket.Seen(900, 7)), 7);
        assertEquals(OptionalLong.of(4_000), history.estimate(TESTS), "a part of a build is never a reason for less");
    }

    @Test
    void aBuildThatTheKernelKilledAsksForMoreNextTime() throws IOException {
        history.begin(TESTS, Instant.now());

        history.learnFrom(killed(new Ticket.Seen(1_000, 7)), 8);

        assertEquals(OptionalLong.of(3_000), history.estimate(TESTS));
    }

    @Test
    void aKilledBuildOfAnOlderVersionTeachesNothing() throws IOException {
        history.begin(TESTS, Instant.now());

        history.learnFrom(killed(Ticket.Seen.NOTHING), 8);

        assertEquals(OptionalLong.empty(), history.estimate(TESTS));
    }

    @Test
    void aProjectThatLostMostOfItsModulesStartsAgain() throws IOException {
        succeed(TESTS, 9_000);
        BuildKind smaller = new BuildKind("acme:shop", 4, TESTS.description(), true, false);
        BuildKind larger = new BuildKind("acme:shop", 40, TESTS.description(), true, false);

        assertEquals(OptionalLong.of(9_000), history.estimate(larger));
        assertEquals(OptionalLong.empty(), history.estimate(smaller));
        succeed(smaller, 1_000);
        assertEquals(OptionalLong.of(1_000), history.estimate(smaller));
    }

    @Test
    void forgetsWhatNobodyBuiltForALongTime() throws IOException {
        succeed(TESTS, 3_000);
        succeed(COMPILE, 1_000);
        for (Path file : PropertyFiles.list(peaks())) {
            Files.setLastModifiedTime(file, FileTime.from(Instant.now().minus(PeakHistory.REMEMBERED.plusDays(1))));
        }

        history.begin(TESTS, Instant.now());

        assertEquals(OptionalLong.of(3_000), history.estimate(TESTS), "in use again");
        assertEquals(OptionalLong.empty(), history.estimate(COMPILE));
    }

    /** The clock can be wrong for a while, and what was learned stays right. */
    @Test
    void filesFromTheFutureStay() throws IOException {
        succeed(COMPILE, 1_000);
        Files.setLastModifiedTime(
                PropertyFiles.list(peaks()).get(0), FileTime.from(Instant.now().plus(Duration.ofDays(9_000))));

        history.begin(TESTS, Instant.now());

        assertEquals(OptionalLong.of(1_000), history.estimate(COMPILE));
    }

    @Test
    void deletesFilesThatWereNeverFinished() throws IOException {
        Path left = Files.createFile(Files.createDirectories(peaks()).resolve("write1.tmp"));
        Path current = Files.createFile(peaks().resolve("write2.tmp"));
        Files.setLastModifiedTime(left, FileTime.from(Instant.now().minus(Duration.ofHours(2))));

        history.begin(TESTS, Instant.now());

        assertFalse(Files.exists(left));
        assertTrue(Files.exists(current));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "peaks-mb=", "peaks-mb=x,-5,,99999999999999999999", "peaks-mb=\\u12", "raised-mb=no\nmodules=x"})
    void aDamagedFileIsReplacedByTheNextBuild(String content) throws IOException {
        succeed(TESTS, 3_000);
        Files.writeString(PropertyFiles.list(peaks()).get(0), content);

        assertEquals(OptionalLong.empty(), history.estimate(TESTS));
        history.begin(TESTS, Instant.now());
        succeed(TESTS, 2_000);
        assertEquals(OptionalLong.of(2_000), history.estimate(TESTS));
    }

    @Test
    void canForgetOneProjectOrAll() throws IOException {
        succeed(TESTS, 3_000);
        succeed(COMPILE, 1_000);
        BuildKind other = new BuildKind("acme:other", 1, "goals=[verify]", true, false);
        succeed(other, 500);

        assertEquals(2, history.forget("acme:shop"::equals));
        assertEquals(OptionalLong.empty(), history.estimate(TESTS));
        assertEquals(OptionalLong.of(500), history.estimate(other));
        assertEquals(1, history.forget(project -> true));
        assertEquals(List.of(), PropertyFiles.list(peaks()));
    }

    private void succeed(BuildKind kind, long peak) throws IOException {
        history.record(kind, SUCCEEDED, recording(peak, "core surefire:test"), 2_000);
    }

    private static MemoryRecorder.Recording recording(long peak, String step) {
        return new MemoryRecorder.Recording(peak, step, 9_000, List.of(new MemoryRecorder.StepPeak(step, peak)));
    }

    private Path peaks() {
        return home.resolve("peaks");
    }

    private static Ticket killed(Ticket.Seen seen) {
        return new Ticket(
                1,
                0,
                TESTS.key(),
                Instant.EPOCH,
                Duration.ZERO,
                Optional.of(Instant.EPOCH),
                Optional.empty(),
                2_000,
                "shop",
                "",
                new Workplace("/work/shop", ""),
                Set.of(),
                false,
                false,
                seen);
    }

    private static BuildKind kind(String description, boolean runsTests) {
        return new BuildKind("acme:shop", 10, description, runsTests, false);
    }
}

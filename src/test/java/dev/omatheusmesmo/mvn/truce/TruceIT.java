package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(OS.LINUX)
class TruceIT {

    private static final Map<String, String> PERSON = Map.of();
    private static final Map<String, String> AGENT = Map.of("CLAUDECODE", "1");
    private static final long ESTIMATE = 2_000;

    @TempDir
    Path directory;

    private MavenFixture maven;

    @BeforeEach
    void createFixture() throws IOException {
        maven = new MavenFixture(directory);
    }

    @Test
    void aPersonSeesNothingWhenThereIsRoom() throws Exception {
        MavenFixture.Build build = maven.start(maven.project("sample", ""), PERSON, List.of());

        assertEquals(0, build.exitCode(), build.output());
        assertFalse(build.output().contains(Messages.PREFIX), build.output());
        assertEquals(1, PropertyFiles.list(maven.truceHome().resolve("peaks")).size());
        assertEquals(List.of(), PropertyFiles.list(maven.truceHome().resolve("builds")));
    }

    @Test
    void anAgentLearnsWhereThePeakWas() throws Exception {
        Path project = maven.project("sample", "<sleep seconds='3'/>");

        MavenFixture.Build build = maven.start(project, AGENT, List.of());

        assertEquals(0, build.exitCode(), build.output());
        assertTrue(build.output().contains("Peak memory "), build.output());
        assertTrue(build.output().contains(", highest during sample antrun:run."), build.output());
    }

    @Test
    void isOffInContinuousIntegration() throws Exception {
        MavenFixture.Build build = maven.start(maven.project("sample", ""), Map.of("CI", "true"), List.of());

        assertEquals(0, build.exitCode(), build.output());
        assertFalse(Files.exists(maven.truceHome()));
    }

    @Test
    void aQuietAgentBuildStillSaysThatItWaits() throws Exception {
        MavenFixture.Build build = maven.start(
                maven.project("sample", "<touch file='ran'/>"), AGENT, noRoom("-Dtruce.max-wait=PT2S", "--quiet"));

        assertEquals(0, build.exitCode(), build.output());
        assertTrue(build.output().contains("Waiting for memory"), build.output());
        assertTrue(build.output().contains("It is queued, not stuck"), build.output());
        assertTrue(build.output().contains("Starting anyway"), build.output());
        assertTrue(Files.exists(directory.resolve("sample/ran")));
    }

    @Test
    void canRefuseToStartWithoutRoom() throws Exception {
        MavenFixture.Build build = maven.start(
                maven.project("sample", "<touch file='ran'/>"),
                AGENT,
                noRoom("-Dtruce.max-wait=PT1S", "-Dtruce.on-timeout=fail"));

        assertNotEquals(0, build.exitCode(), build.output());
        assertTrue(build.output().contains("No goal ran, so this says nothing about the code"), build.output());
        assertFalse(Files.exists(directory.resolve("sample/ran")));
        assertEquals(List.of(), PropertyFiles.list(maven.truceHome().resolve("builds")));
    }

    @Test
    void aBuildInAnotherProjectWaitsUntilTheFirstEnds() throws Exception {
        List<String> roomForOne = roomForOne();
        MavenFixture.Build first =
                maven.start(maven.project("first", "<echo>holding</echo><sleep seconds='8'/>"), AGENT, roomForOne);
        first.awaitOutput("holding");

        MavenFixture.Build second = maven.start(maven.project("second", ""), AGENT, roomForOne);

        assertEquals(0, second.exitCode(), second.output());
        assertFalse(first.process().isAlive(), second.output());
        assertTrue(second.output().contains("Running now: first (claude-code)."), second.output());
        assertTrue(second.output().contains("after waiting"), second.output());
    }

    @Test
    void aKilledBuildGivesItsPlaceBack() throws Exception {
        List<String> roomForOne = roomForOne();
        MavenFixture.Build first =
                maven.start(maven.project("first", "<echo>holding</echo><sleep seconds='90'/>"), PERSON, roomForOne);
        first.awaitOutput("holding");
        MavenFixture.Build second = maven.start(maven.project("second", ""), PERSON, roomForOne);
        second.awaitOutput("Waiting for memory");

        first.process().destroyForcibly().waitFor();

        assertEquals(0, second.exitCode(), second.output());
        assertFalse(second.output().contains("Starting anyway"), second.output());
    }

    @Test
    void mavenStartedByABuildDoesNotWaitForIt() throws Exception {
        List<String> arguments = roomForOne();
        Path inner = maven.project("inner", "");
        String command = Stream.concat(MavenFixture.command().stream().skip(1), arguments.stream())
                .map(argument -> "<arg value='" + argument + "'/>")
                .collect(Collectors.joining());
        Path outer = maven.project("outer", "<exec executable='" + MavenFixture.command().get(0) + "' dir='" + inner
                + "' failonerror='true'>" + command + "<arg value='validate'/></exec>");

        MavenFixture.Build build = maven.start(outer, PERSON, arguments);

        assertEquals(0, build.exitCode(), build.output());
        assertFalse(build.output().contains("Waiting for"), build.output());
    }

    /** Fits only on a computer that uses no memory at all, so the build has to wait. */
    private static List<String> noRoom(String... more) {
        return Stream.concat(
                        Stream.of("-Dtruce.default-estimate=512M", "-Dtruce.reserve=" + (memory().total() - 512) + "M"),
                        Stream.of(more))
                .toList();
    }

    private static List<String> roomForOne() {
        long reserve = memory().available() - ESTIMATE - ESTIMATE / 2;
        return List.of("-Dtruce.default-estimate=" + ESTIMATE + "M", "-Dtruce.reserve=" + reserve + "M");
    }

    private static MemorySnapshot memory() {
        return new LinuxMemory().snapshot().orElseThrow();
    }
}

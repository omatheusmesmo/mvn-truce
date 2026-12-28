package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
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

    @AfterEach
    void closeFixture() throws Exception {
        maven.close();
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
    void aProfileThatAPropertyActivatesMakesAnotherKindOfBuild() throws Exception {
        Path project = maven.project("sample", "");
        Files.writeString(project.resolve("pom.xml"), Files.readString(project.resolve("pom.xml")).replace("</project>", """
                  <profiles>
                    <profile>
                      <id>native-image</id>
                      <activation><property><name>native</name></property></activation>
                    </profile>
                  </profiles>
                </project>
                """));

        for (List<String> arguments : List.of(List.<String>of(), List.<String>of(), List.of("-Dnative"))) {
            MavenFixture.Build build = maven.start(project, PERSON, arguments);
            assertEquals(0, build.exitCode(), build.output());
        }

        assertEquals(2, PropertyFiles.list(maven.truceHome().resolve("peaks")).size());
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
        assertFalse(Files.exists(maven.truceHome().resolve("builds")));
    }

    @Test
    void aQuietAgentBuildStillSaysThatItWaits() throws Exception {
        MavenFixture.Build build = maven.start(
                maven.project("sample", "<touch file='ran'/>"), AGENT, noRoom("-Dtruce.max-wait=PT2S", "--quiet"));

        assertEquals(0, build.exitCode(), build.output());
        assertTrue(build.output().contains("Queued, no goal has run yet: it needs 512 MB"), build.output());
        assertTrue(build.output().contains("state=queued reason=memory need_mb=512 "), build.output());
        assertTrue(build.output().contains("state=started_without_room"), build.output());
        assertTrue(Files.exists(directory.resolve("sample/ran")));
    }

    @Test
    void canRefuseToStartWithoutRoom() throws Exception {
        MavenFixture.Build build = maven.start(
                maven.project("sample", "<touch file='ran'/>"),
                AGENT,
                noRoom("-Dtruce.max-wait=PT1S", "-Dtruce.on-timeout=fail"));

        assertNotEquals(0, build.exitCode(), build.output());
        assertTrue(build.output().contains("No goal ran, so this is not a failure of the code. state=not_started"), build.output());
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
        assertTrue(second.output().contains("running now: first (claude-code)."), second.output());
        assertTrue(second.output().contains("after waiting"), second.output());
    }

    @Test
    void aBuildGoesOnWithAWarningWhenItsHomeCannotBeWritten() throws Exception {
        Path home = maven.truceHome();
        assertTrue(home.toFile().setWritable(false));
        assumeFalse(Files.isWritable(home), "the user can write everywhere");
        try {
            MavenFixture.Build build = maven.start(maven.project("sample", "<touch file='ran'/>"), PERSON, List.of());

            assertEquals(0, build.exitCode(), build.output());
            assertTrue(build.output().contains("Off for this build after a problem"), build.output());
            assertTrue(Files.exists(directory.resolve("sample/ran")));
        } finally {
            home.toFile().setWritable(true);
        }
    }

    @Test
    void aBuildInASandboxSaysThatItCannotSeeTheOthers() throws Exception {
        Path project = maven.project("sample", "<touch file='ran'/>");
        List<String> sandbox = List.of("unshare", "--map-root-user", "--pid", "--fork", "--mount-proc");
        assumeTrue(works(sandbox), "needs the right to make a sandbox");

        MavenFixture.Build build = maven.start(sandbox, project, PERSON, List.of());

        assertEquals(0, build.exitCode(), build.output());
        assertTrue(build.output().contains("the builds outside cannot see each other"), build.output());
        assertTrue(Files.exists(directory.resolve("sample/ran")));
    }

    private static boolean works(List<String> sandbox) throws InterruptedException {
        try {
            return new ProcessBuilder(Stream.concat(sandbox.stream(), Stream.of("true")).toList())
                    .start()
                    .waitFor() == 0;
        } catch (IOException e) {
            return false;
        }
    }

    @Test
    void aKilledBuildGivesItsPlaceBack() throws Exception {
        List<String> roomForOne = roomForOne();
        MavenFixture.Build first =
                maven.start(maven.project("first", "<echo>holding</echo><sleep seconds='90'/>"), PERSON, roomForOne);
        first.awaitOutput("holding");
        MavenFixture.Build second = maven.start(maven.project("second", ""), PERSON, roomForOne);
        second.awaitOutput("Queued, no goal has run yet");

        first.process().destroyForcibly().waitFor();

        assertEquals(0, second.exitCode(), second.output());
        assertFalse(second.output().contains("Starting after waiting"), second.output());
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
        assertFalse(build.output().contains("Queued"), build.output());
    }

    @Test
    void twoBuildsInOneDirectoryTakeTurns() throws Exception {
        Path project = maven.project("sample", "<echo>holding</echo><sleep seconds='5'/>");
        List<String> small = List.of("-Dtruce.default-estimate=300M", "-Dtruce.reserve=0M", "package");
        MavenFixture.Build first = maven.start(project, AGENT, small);
        first.awaitOutput("holding");

        MavenFixture.Build second = maven.start(project, AGENT, small);

        assertEquals(0, second.exitCode(), second.output());
        assertEquals(0, first.exitCode(), first.output());
        assertTrue(second.output().contains("another build writes to the same directory"), second.output());
        assertTrue(second.output().contains("reason=directory"), second.output());
    }

    @Test
    void aBuildThatGrowsTooMuchIsStoppedAlone() throws Exception {
        MavenFixture.Build build = maven.start(
                hungryProject(),
                agentWithSystemd(),
                List.of("-Dtruce.limit=600M", "-Dtruce.default-estimate=300M", "-Dtruce.reserve=0M"));

        assertEquals(1, build.exitCode(), build.output());
        assertTrue(build.output().contains("reached its memory limit of 600 MB"), build.output());
        assertTrue(build.output().contains("state=reached_limit limit_mb=600 scope=build"), build.output());
    }

    /** Swap is off for the group of this test, or it would hold what the hungry build takes beyond the limit. */
    @Test
    void theBuildsTogetherCannotTakeMoreThanTheSharedLimit() throws Exception {
        Map<String, String> environment = agentWithSystemd();
        maven.settings("truce.reserve=" + (memory().total() - 900) + "M");
        MavenFixture.systemd("set-property", "--runtime", maven.slice(), "MemorySwapMax=0");

        MavenFixture.Build build = maven.start(
                hungryProject(),
                environment,
                List.of("-Dtruce.default-estimate=300M", "-Dtruce.reserve=0M", "-Dtruce.report=off"));

        assertEquals(1, build.exitCode(), build.output());
        assertTrue(build.output().contains("the builds together reached their memory limit of 900 MB"), build.output());
        assertTrue(build.output().contains("state=reached_limit limit_mb=900 scope=shared"), build.output());
    }

    @Test
    void theSharedLimitDoesNotShrinkTheHeapOfTheTests() throws Exception {
        Map<String, String> environment = agentWithSystemd();
        Path project = maven.project("sample", "<exec executable='sh'><arg value='check.sh'/></exec>");
        Files.writeString(project.resolve("check.sh"), "cat /proc/self/cgroup\n" + java()
                + " -XX:+PrintFlagsFinal -version 2>&1 | grep ' MaxHeapSize '\n");

        MavenFixture.Build build = maven.start(project, environment, List.of("-Dtruce.default-estimate=300M"));

        assertEquals(0, build.exitCode(), build.output());
        assertTrue(build.output().contains(maven.slice() + "/mvn-truce-" + build.process().pid() + ".scope"), build.output());
        Matcher heap = Pattern.compile("MaxHeapSize += (\\d+)").matcher(build.output());
        assertTrue(heap.find(), build.output());
        assertTrue(Long.parseLong(heap.group(1)) > 300L * 1024 * 1024, build.output());
    }

    /** Takes 1 GB at once. */
    private Path hungryProject() throws IOException {
        return maven.project("sample", "<exec executable='" + java() + "' failonerror='true'>"
                + "<arg value='-Xms1g'/><arg value='-Xmx1g'/><arg value='-XX:+AlwaysPreTouch'/>"
                + "<arg value='-version'/></exec>");
    }

    private static String java() {
        return Path.of(System.getProperty("java.home"), "bin/java").toString();
    }

    private static Map<String, String> agentWithSystemd() {
        String runtime = System.getenv(MavenFixture.SYSTEMD);
        assumeTrue(runtime != null, "needs the systemd of a user");
        assumeFalse(new LinuxMemory().limited(), "a limited build keeps the limit it has");
        return Map.of("CLAUDECODE", "1", MavenFixture.SYSTEMD, runtime);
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

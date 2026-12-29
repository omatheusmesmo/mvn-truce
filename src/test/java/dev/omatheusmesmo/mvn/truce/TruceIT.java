package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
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
    /** A third of what is free, so other programs can take or free half as much without changing the result. */
    private static final long ESTIMATE = memory().available() / 3;
    private static final String ARGUMENTS_PRINTED = "<$HOME><a  b><it's \"quoted\"><><*><$$>";

    /** Holds what the build has until {@link #letGo}, however long another build needs to come and wait for it. */
    private static final String HOLD = "<echo>holding</echo>"
            + "<waitfor maxwait='100' maxwaitunit='second'><available file='go'/></waitfor>";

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
    void saysOnceThatASettingHasNoEffect() throws Exception {
        MavenFixture.Build build = maven.start(
                maven.project("sample", ""), PERSON, List.of("-Dtruce.resreve=4G", "-Dtruce.max-wait=soon"));

        assertEquals(0, build.exitCode(), build.output());
        assertEquals(2, build.output().split("truce.resreve on the command line is not a setting", -1).length, build.output());
        assertTrue(build.output().contains("truce.max-wait=soon on the command line is not valid."), build.output());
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
        assertTrue(build.output().contains("Queued and not started yet: it needs 512 MB"), build.output());
        assertTrue(build.output().contains("state=queued reason=memory need_mb=512 "), build.output());
        assertTrue(build.output().contains("state=started_without_room"), build.output());
        assertTrue(Files.exists(directory.resolve("sample/ran")));
    }

    @Test
    void theOutputOfAQuietBuildStaysCleanWhileItWaits() throws Exception {
        MavenFixture.Build build =
                maven.evaluateVersion(maven.project("sample", ""), AGENT, noRoom("-Dtruce.max-wait=PT1S", "compile"));

        assertEquals(0, build.exitCode(), build.errors());
        assertEquals("1.0.0", build.output());
        assertTrue(build.errors().contains("state=queued"), build.errors());
        assertTrue(build.errors().contains("state=started_without_room"), build.errors());
    }

    @Test
    void aFilterOnTheOutputDoesNotHideTheQueue() throws Exception {
        MavenFixture.Build build = maven.startWithErrorsApart(
                maven.project("sample", ""), AGENT, noRoom("-Dtruce.max-wait=PT1S"));

        assertEquals(0, build.exitCode(), build.output());
        assertTrue(build.errors().contains("state=queued"), build.errors());
        assertTrue(build.errors().contains("state=started_without_room"), build.errors());
        assertFalse(build.output().contains("state="), build.output());
        assertTrue(build.output().contains("Peak memory "), build.output());
    }

    @Test
    void aGoalThatOnlyShowsSomethingDoesNotWait() throws Exception {
        MavenFixture.Build build = maven.evaluateVersion(maven.project("sample", ""), AGENT, noRoom());

        assertEquals(0, build.exitCode(), build.errors());
        assertEquals("1.0.0", build.output());
        assertFalse(build.errors().contains(Messages.PREFIX), build.errors());
        assertFalse(Files.exists(maven.truceHome().resolve("peaks")));
    }

    @Test
    void canRefuseToStartWithoutRoom() throws Exception {
        MavenFixture.Build build = maven.start(
                maven.project("sample", "<touch file='ran'/>"),
                AGENT,
                noRoom("-Dtruce.max-wait=PT1S", "-Dtruce.on-timeout=fail"));

        assertNotEquals(0, build.exitCode(), build.output());
        assertTrue(build.output().contains("Nothing ran, so this is not a failure of the code. state=not_started"), build.output());
        assertFalse(Files.exists(directory.resolve("sample/ran")));
        assertEquals(List.of(), PropertyFiles.list(maven.truceHome().resolve("builds")));
    }

    @Test
    void aBuildInAnotherProjectWaitsUntilTheFirstEnds() throws Exception {
        List<String> roomForOne = roomForOne();
        Path project = maven.project("first", HOLD);
        MavenFixture.Build first = maven.start(project, AGENT, roomForOne);
        first.awaitOutput("holding");

        MavenFixture.Build second = maven.start(maven.project("second", ""), AGENT, roomForOne);
        second.awaitOutput("reason=memory");
        letGo(project);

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

    /** The environment of the tests has no locale, so Java cannot express a path with accents there. */
    @Test
    void aBuildWithoutALocaleRunsBesideADirectoryWithAccents() throws Exception {
        assumeTrue(Charset.defaultCharset().equals(StandardCharsets.UTF_8), "the test has to create the directory");
        Path accents = Files.createDirectories(directory.resolve("a\u00e7a\u00ed"));
        MavenFixture.Build first = maven.run(
                accents, Map.of("LC_ALL", "C.UTF-8"), List.of("sh", "-c", "echo holding; sleep 60"));
        first.awaitOutput("holding");

        MavenFixture.Build second = maven.start(maven.project("sample", ""), AGENT, noRoom("-Dtruce.max-wait=PT1S", "-Dtruce.on-timeout=fail"));

        assertNotEquals(0, second.exitCode(), second.output());
        assertTrue(second.output().contains("running now: sh in a"), second.output());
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
        MavenFixture.Build second = maven.start(
                maven.project("second", ""), PERSON, Stream.concat(roomForOne.stream(), Stream.of("--quiet")).toList());
        second.awaitOutput("Queued and not started yet");

        first.process().destroyForcibly().waitFor();

        assertEquals(0, second.exitCode(), second.output());
        assertFalse(second.output().contains("Starting after waiting"), second.output());
        assertTrue(second.output().contains("[mvn-truce] Started after waiting "), second.output());
    }

    @Test
    void aBuildThatWasStoppedWhileItWaitedGetsItsPlaceBack() throws Exception {
        Path project = maven.project("sample", "");
        String back = "This build is back in the place in the queue that it had before it was stopped";
        Instant arrived = null;
        for (boolean kill : List.of(false, true, true)) {
            MavenFixture.Build build = maven.start(project, AGENT, noRoom());
            build.awaitOutput("Queued and not started yet");
            assertEquals(arrived != null, build.output().contains(back), build.output());
            Ticket ticket = new TicketStore(maven.truceHome()).alive().get(0);
            assertEquals(arrived == null ? ticket.queuedAt() : arrived, ticket.queuedAt());
            arrived = ticket.queuedAt();
            if (kill) {
                build.process().destroyForcibly().waitFor();
            } else {
                build.process().destroy();
                build.process().waitFor();
            }
        }

        MavenFixture.Build other = maven.start(maven.project("other", ""), AGENT, noRoom("-Dtruce.max-wait=PT1S"));

        assertEquals(0, other.exitCode(), other.output());
        assertFalse(other.output().contains(back), other.output());
    }

    @Test
    void aCommandThatWasStoppedWhileItWaitedGetsItsPlaceBack() throws Exception {
        maven.settings("truce.default-estimate=512M", "truce.reserve=" + (memory().total() - 512) + "M");
        MavenFixture.Build first = maven.run(directory, AGENT, List.of("true"));
        first.awaitOutput("Queued and not started yet");
        first.process().destroy();
        first.process().waitFor();

        MavenFixture.Build second = maven.run(directory, AGENT, List.of("true"));

        second.awaitOutput("Queued and not started yet");
        assertTrue(second.output().contains("place=kept waited_s="), second.output());
    }

    @Test
    void mavenStartedByABuildDoesNotWaitForIt() throws Exception {
        List<String> arguments = roomForOne();
        Path inner = maven.project("inner", "");
        String command = Stream.concat(MavenFixture.command().stream().skip(1), arguments.stream())
                .map(argument -> "<arg value='" + argument + "'/>")
                .collect(Collectors.joining());
        Path outer = maven.project("outer", "<exec executable='" + MavenFixture.command().get(0) + "' dir='" + inner
                + "' failonerror='true'>" + command + "<arg value='compile'/></exec>");

        MavenFixture.Build build = maven.start(outer, PERSON, arguments);

        assertEquals(0, build.exitCode(), build.output());
        assertFalse(build.output().contains("Queued"), build.output());
    }

    @Test
    void twoBuildsInOneDirectoryTakeTurns() throws Exception {
        Path project = maven.project("sample", HOLD);
        List<String> small = List.of("-Dtruce.default-estimate=300M", "-Dtruce.reserve=0M", "package");
        MavenFixture.Build first = maven.start(project, AGENT, small);
        first.awaitOutput("holding");

        MavenFixture.Build second = maven.start(project, AGENT, small);
        second.awaitOutput("reason=directory");
        letGo(project);

        assertEquals(0, second.exitCode(), second.output());
        assertEquals(0, first.exitCode(), first.output());
        assertTrue(second.output().contains("another build writes to the same directory"), second.output());
        assertTrue(second.output().contains("reason=directory"), second.output());
    }

    @Test
    void twoBuildsInOneDirectoryTakeTurnsWithoutTheLockToo() throws Exception {
        Path project = maven.project("sample", "<available file='busy' property='clash'/><fail if='clash'/>"
                + "<touch file='busy'/><sleep seconds='3'/><delete file='busy'/>");
        try (LockHolder lock = new LockHolder(maven.truceHome())) {
            lock.take();
            MavenFixture.Build first = maven.start(project, AGENT, List.of("package"));
            MavenFixture.Build second = maven.start(project, AGENT, List.of("package"));

            assertEquals(0, first.exitCode(), first.output());
            assertEquals(0, second.exitCode(), second.output());
            assertTrue(first.output().contains("state=started_without_queue"), first.output());
            assertTrue(second.output().contains("process " + lock.process().pid() + " (java) holds "), second.output());
        }
    }

    @Test
    void aBuildIsNotForcedWhileAnotherOneWritesToItsDirectory() throws Exception {
        Path project = maven.project("sample", HOLD);
        List<String> impatient = List.of(
                "-Dtruce.default-estimate=300M", "-Dtruce.reserve=0M", "-Dtruce.max-wait=PT1S", "package");
        MavenFixture.Build first = maven.start(project, AGENT, impatient);
        first.awaitOutput("holding");

        MavenFixture.Build second = maven.start(project, AGENT, impatient);
        second.awaitOutput("reason=directory");
        Thread.sleep(3_000);
        letGo(project);
        second.awaitOutput("holding");

        assertFalse(first.process().isAlive(), second.output());
        assertEquals(0, second.exitCode(), second.output());
        assertTrue(second.output().contains("It starts on its own when that build ends."), second.output());
        assertFalse(second.output().contains("state=started_without_room"), second.output());
    }

    @Test
    void aCommandGetsItsArgumentsUnchangedInsideTheSharedGroup() throws Exception {
        MavenFixture.Build build = maven.run(directory, agentWithSystemd(), printing());

        assertEquals(42, build.exitCode(), build.output());
        assertTrue(build.output().contains(ARGUMENTS_PRINTED), build.output());
        assertTrue(build.output().contains(maven.slice() + "/mvn-truce-"), build.output());
        assertTrue(build.output().contains("Peak memory "), build.output());
    }

    @Test
    void aCommandRunsWithoutSystemdToo() throws Exception {
        MavenFixture.Build build = maven.run(directory, PERSON, printing());

        assertEquals(42, build.exitCode(), build.output());
        assertTrue(build.output().contains(ARGUMENTS_PRINTED), build.output());
        assertFalse(build.output().contains(Messages.PREFIX), build.output());
    }

    @Test
    void aCommandWaitsForAMavenBuild() throws Exception {
        Path project = maven.project("first", HOLD + "<touch file='secret'/>");
        MavenFixture.Build first = maven.start(project, AGENT, roomForOne());
        first.awaitOutput("holding");

        MavenFixture.Build second = maven.run(
                directory, commandWithRoomForOne("PT10M", "run"), List.of("test", "-e", "first/secret"));
        second.awaitOutput("reason=memory");
        letGo(project);

        assertEquals(0, second.exitCode(), second.output());
        assertTrue(second.output().contains("Queued and not started yet: "), second.output());
        assertTrue(second.output().contains("running now: first (claude-code)."), second.output());
        for (Path file : PropertyFiles.list(maven.truceHome().resolve("peaks"))) {
            assertFalse(Files.readString(file).contains("secret"));
        }
    }

    @Test
    void aCommandCanBeRefused() throws Exception {
        MavenFixture.Build first = maven.start(
                maven.project("first", "<echo>holding</echo><sleep seconds='60'/>"), AGENT, roomForOne());
        first.awaitOutput("holding");

        MavenFixture.Build second = maven.run(directory, commandWithRoomForOne("PT1S", "fail"), List.of("touch", "ran"));

        assertEquals(75, second.exitCode(), second.output());
        assertTrue(second.output().contains("Nothing ran, so this is not a failure of the code."), second.output());
        assertFalse(Files.exists(directory.resolve("ran")));
    }

    @Test
    void saysWhenTheLocaleChangesAnArgument() throws Exception {
        assumeTrue(Charset.defaultCharset().equals(StandardCharsets.UTF_8), "the test has to pass the argument");
        List<String> command = List.of("test", "a\u00e7a\u00ed", "=", "a\u00e7a\u00ed");

        assertTrue(maven.run(directory, PERSON, command).awaitEnd().contains("This locale cannot express"));
        assertEquals("", maven.run(directory, Map.of("LC_ALL", "C.UTF-8"), command).awaitEnd());
    }

    @Test
    void theJarExplainsItselfAndRefusesWhatItDoesNotKnow() throws Exception {
        MavenFixture.Build help = maven.jar(directory, PERSON, List.of("--help"));
        assertEquals(0, help.exitCode(), help.output());
        assertTrue(help.output().startsWith("Usage: "), help.output());

        for (List<String> wrong : List.of(List.of("--jsno"), List.of("stats", "--days", "0"), List.of("run", "true"), List.of("run", "--"))) {
            MavenFixture.Build build = maven.jar(directory, PERSON, wrong);
            assertEquals(2, build.exitCode(), build.output());
            assertTrue(build.output().startsWith("Usage: "), build.output());
        }
    }

    /** The one that finds the ticket takes over what the killed build used until then. */
    @Test
    void aBuildThatWasKilledStillTeachesWhatItUsed() throws Exception {
        MavenFixture.Build first =
                maven.start(maven.project("first", "<sleep seconds='90'/>"), PERSON, List.of());
        await(() -> new TicketStore(maven.truceHome()).alive().stream().anyMatch(ticket -> ticket.seen().peak() > 0));
        assertEquals(List.of(), learned("raised-mb"));

        first.process().destroyForcibly().waitFor();
        MavenFixture.Build second = maven.start(maven.project("second", ""), PERSON, List.of());

        assertEquals(0, second.exitCode(), second.output());
        assertEquals(1, learned("raised-mb").size());
        assertEquals(1, learned("peaks-mb").size(), "only the second build has a peak that is complete");
    }

    @Test
    void canForgetWhatItLearned() throws Exception {
        for (String program : List.of("true", "sh")) {
            MavenFixture.Build build = maven.run(directory, PERSON, List.of(program, "/dev/null"));
            assertEquals(0, build.exitCode(), build.output());
        }

        MavenFixture.Build one = maven.jar(directory, PERSON, List.of("forget", "--project", "true"));
        assertEquals("Forgot the memory of 1 kind of builds.\n", one.awaitEnd());
        MavenFixture.Build wrong = maven.jar(directory, PERSON, List.of("forget", "sh"));
        assertEquals(2, wrong.exitCode(), wrong.output());
        assertEquals(1, learned("project").size());
        MavenFixture.Build all = maven.jar(directory, PERSON, List.of("forget"));
        assertEquals("Forgot the memory of 1 kind of builds.\n", all.awaitEnd());
        assertEquals(List.of(), learned("project"));
    }

    @Test
    void statsTellHowEachBuildEnded() throws Exception {
        MavenFixture.Build killed =
                maven.start(maven.project("killed", "<sleep seconds='90'/>"), PERSON, List.of());
        await(() -> new TicketStore(maven.truceHome()).alive().stream().anyMatch(ticket -> ticket.seen().peak() > 0));
        killed.process().destroyForcibly().waitFor();
        maven.start(maven.project("good", ""), PERSON, List.of()).awaitEnd();
        maven.start(maven.project("bad", "<fail/>"), PERSON, List.of()).awaitEnd();
        maven.start(maven.project("forced", ""), AGENT, noRoom("-Dtruce.max-wait=PT1S")).awaitEnd();
        maven.start(maven.project("refused", ""), AGENT, noRoom("-Dtruce.max-wait=PT1S", "-Dtruce.on-timeout=fail"))
                .awaitEnd();
        MavenFixture.Build command = maven.run(directory, PERSON, List.of("sh", "-c", "echo ready; sleep 90"));
        command.awaitOutput("ready");
        command.process().destroy();
        command.awaitEnd();

        String stats = maven.jar(directory, PERSON, List.of("stats", "--json")).awaitEnd();

        assertTrue(stats.contains("\"builds\":6,\"ended\":{\"failed\":1,\"not_started\":1,\"stopped\":2,\"succeeded\":2},"
                + "\"started_by\":{\"claude-code\":2,\"person\":4},\"waited\":2,\"waited_for\":{\"memory\":2},"), stats);
        assertTrue(stats.contains("\"started_without_room\":1,"), stats);
        for (String end : List.of("killed stopped", "good succeeded", "bad failed", "forced succeeded",
                "refused not_started", "sh stopped")) {
            String[] words = end.split(" ");
            assertTrue(stats.contains("{\"project\":\"" + words[0] + "\",\"builds\":1,\"ended\":{\"" + words[1] + "\":1}"), stats);
        }
    }

    /** What a new version of the jar does to the commands that the old one started, even when a copy goes wrong. */
    @Test
    void aCommandEndsNormallyWhenTheJarIsReplaced() throws Exception {
        Path jar = Files.copy(Path.of(System.getProperty("it.jar")), directory.resolve("installed.jar"));
        MavenFixture.Build build = maven.jar(
                jar, directory, AGENT, List.of("run", "--", "sh", "-c", "echo ready; while [ ! -e go ]; do sleep 0.1; done; exit 7"));
        build.awaitOutput("ready");

        Files.write(jar, new byte[(int) Files.size(jar)], StandardOpenOption.TRUNCATE_EXISTING);
        Files.createFile(directory.resolve("go"));

        assertEquals(7, build.exitCode(), build.output());
        assertTrue(build.output().contains("[mvn-truce] There is no report after a problem: "), build.output());
        assertFalse(build.output().contains("Exception in thread"), build.output());
        assertEquals(List.of(), PropertyFiles.list(maven.truceHome().resolve("builds")));
    }

    private List<String> learned(String property) throws IOException {
        return PropertyFiles.list(maven.truceHome().resolve("peaks")).stream()
                .map(file -> PropertyFiles.read(file).getProperty(property))
                .filter(Objects::nonNull)
                .toList();
    }

    @Test
    void aStoppedCommandLeavesNothingBehind() throws Exception {
        Files.writeString(directory.resolve("stay.sh"), "sleep 300 &\necho child $!\nwait\n");
        MavenFixture.Build build = maven.run(directory, PERSON, List.of("sh", "stay.sh"));
        build.awaitOutput("child ");
        assertEquals(1, PropertyFiles.list(maven.truceHome().resolve("builds")).size());

        build.process().destroy();

        assertEquals(143, build.exitCode(), build.output());
        assertEquals(List.of(), PropertyFiles.list(maven.truceHome().resolve("builds")));
        long child = Long.parseLong(build.output().replaceAll("(?s).*child (\\d+).*", "$1"));
        assertTrue(ProcessTable.start(child).isEmpty(), build.output());
    }

    @Test
    void aStoppedCommandKeepsItsOwnExitCode() throws Exception {
        Files.writeString(
                directory.resolve("polite.sh"), "trap 'exit 7' TERM\nsleep 300 &\necho ready\nwait\n");
        MavenFixture.Build build = maven.run(directory, PERSON, List.of("sh", "polite.sh"));
        build.awaitOutput("ready");

        build.process().destroy();

        assertEquals(7, build.exitCode(), build.output());
    }

    @Test
    void aCommandKeepsItsPlaceWhenTheProcessThatStartedItIsKilled() throws Exception {
        MavenFixture.Build first = maven.run(
                directory, commandWithRoomForOne("PT10M", "run"), List.of("sh", "-c", "echo $$; sleep 300; true"));
        first.awaitOutput("\n");
        ProcessHandle command =
                ProcessHandle.of(Long.parseLong(first.output().trim())).orElseThrow();
        try {
            await(() -> tickets().equals(List.of(command.pid())));
            first.process().destroyForcibly().waitFor();

            MavenFixture.Build second = maven.run(directory, commandWithRoomForOne("PT1S", "fail"), List.of("true"));
            assertEquals(75, second.exitCode(), second.output());
            assertTrue(second.output().contains("running now: sh"), second.output());
        } finally {
            command.descendants().forEach(ProcessHandle::destroyForcibly);
            command.destroyForcibly();
        }
        command.onExit().get(10, TimeUnit.SECONDS);
        MavenFixture.Build third = maven.run(directory, commandWithRoomForOne("PT1S", "fail"), List.of("true"));
        assertEquals(0, third.exitCode(), third.output());
    }

    @Test
    void mavenInsideACommandWaitsForItsDirectoryButNotForMemory() throws Exception {
        Path project = maven.project("sample", HOLD + "<echo>released</echo>");
        MavenFixture.Build first = maven.start(
                project, AGENT, List.of("-Dtruce.default-estimate=300M", "-Dtruce.reserve=0M", "package"));
        first.awaitOutput("holding");

        MavenFixture.Build second = maven.runMaven(project, commandWithRoom(), "package");
        second.awaitOutput("reason=directory");
        assertFalse(second.output().contains("holding"), second.output());
        letGo(project);
        second.awaitOutput("holding");

        assertTrue(first.output().contains("released"), second.output());
        assertEquals(0, second.exitCode(), second.output());
        assertFalse(second.output().contains("reason=memory"), second.output());
        assertEquals(List.of(), tickets());
    }

    @Test
    void mavenInsideACommandHoldsItsDirectory() throws Exception {
        Path project = maven.project("sample", HOLD + "<echo>released</echo>");
        MavenFixture.Build first = maven.runMaven(project, commandWithRoom(), "package");
        first.awaitOutput("holding");

        MavenFixture.Build second = maven.start(
                project, AGENT, List.of("-Dtruce.default-estimate=300M", "-Dtruce.reserve=0M", "package"));
        second.awaitOutput("reason=directory");
        letGo(project);
        second.awaitOutput("holding");

        assertTrue(first.output().contains("released"), second.output());
        assertEquals(0, first.exitCode(), first.output());
        assertEquals(0, second.exitCode(), second.output());
        assertTrue(second.output().contains("running now: sample (claude-code) inside another build with pid "), second.output());
    }

    private static void letGo(Path project) throws IOException {
        Files.createFile(project.resolve("go"));
    }

    private static Map<String, String> commandWithRoom() {
        return Map.of("CLAUDECODE", "1", "MVN_TRUCE_DEFAULT_ESTIMATE", "300M", "MVN_TRUCE_RESERVE", "0");
    }

    private List<Long> tickets() throws IOException {
        return new TicketStore(maven.truceHome()).alive().stream().map(Ticket::pid).toList();
    }

    private static void await(Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (!condition.call()) {
            assertTrue(System.nanoTime() < deadline, "took too long");
            Thread.sleep(50);
        }
    }

    @Test
    void aProcessThatStaysAfterTheBuildIsLeftAlone() throws Exception {
        Path project = maven.project("sample", "<echo>built</echo>");
        MavenFixture.Build server = maven.startServer(project, List.of("package", "-Dtruce.report=on"));
        server.awaitOutput("served with exit code");

        assertTrue(server.output().contains("served with exit code 0"), server.output());
        assertTrue(server.output().contains("built"), server.output());
        assertFalse(server.output().contains(Messages.PREFIX), server.output());
        assertFalse(Files.exists(maven.truceHome().resolve("builds")));
        assertEquals(
                Files.readString(Path.of("/proc/self/oom_score_adj")),
                Files.readString(Path.of("/proc/" + server.process().pid() + "/oom_score_adj")));
    }

    @Test
    void theKernelEndsATestJvmBeforeTheDesktop() throws Exception {
        Path project = maven.projectWithTest("sample", "Files.copy(Path.of(\"/proc/self/oom_score_adj\"), Path.of(\"score\"));"
                + "Files.writeString(Path.of(\"pid\"), Long.toString(ProcessHandle.current().pid()));");

        MavenFixture.Build build = maven.start(project, PERSON, List.of("test"));

        assertEquals(0, build.exitCode(), build.output());
        assertEquals("500", Files.readString(project.resolve("score")).trim());
        assertNotEquals(Long.toString(build.process().pid()), Files.readString(project.resolve("pid")));
    }

    @Test
    void theKernelEndsACommandBeforeTheOneThatReports() throws Exception {
        int own = Integer.parseInt(Files.readString(Path.of("/proc/self/oom_score_adj")).trim());
        assumeTrue(own < 500, "these tests run in a build that already has the value");
        MavenFixture.Build build = maven.run(
                directory, PERSON, List.of("sh", "-c", "cat /proc/$PPID/oom_score_adj /proc/self/oom_score_adj; sleep 1;"
                        + " cat /proc/$PPID/oom_score_adj"));

        assertEquals(0, build.exitCode(), build.output());
        assertTrue(build.output().endsWith("500\n" + own + "\n"), build.output());
    }

    private List<String> printing() throws IOException {
        Files.writeString(directory.resolve("print.sh"), "cat /proc/self/cgroup\nprintf '<%s>' \"$@\"\nexit 42\n");
        return List.of("sh", "print.sh", "$HOME", "a  b", "it's \"quoted\"", "", "*", "$$");
    }

    private static Map<String, String> commandWithRoomForOne(String maxWait, String onTimeout) {
        return Map.of(
                "CLAUDECODE", "1",
                "MVN_TRUCE_DEFAULT_ESTIMATE", ESTIMATE + "M",
                "MVN_TRUCE_RESERVE", reserveForOne() + "M",
                "MVN_TRUCE_MAX_WAIT", maxWait,
                "MVN_TRUCE_ON_TIMEOUT", onTimeout);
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

        assumeFalse(build.exitCode() == 137, "the kernel ended Maven too, before the first process was gone");
        assertEquals(1, build.exitCode(), build.output());
        assertTrue(build.output().contains("the builds together reached their memory limit of 900 MB"), build.output());
        assertTrue(build.output().contains("state=reached_limit limit_mb=900 scope=shared"), build.output());
        assertTrue(Long.parseLong(learned("raised-mb").get(0)) >= 450, "half as much again as the 300 MB it asked for");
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
        return List.of("-Dtruce.default-estimate=" + ESTIMATE + "M", "-Dtruce.reserve=" + reserveForOne() + "M");
    }

    private static long reserveForOne() {
        return memory().available() - ESTIMATE - ESTIMATE / 2;
    }

    private static MemorySnapshot memory() {
        return new LinuxMemory().snapshot().orElseThrow();
    }
}

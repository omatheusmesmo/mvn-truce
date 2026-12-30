package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.Properties;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.apache.maven.execution.DefaultMavenExecutionRequest;
import org.apache.maven.execution.DefaultMavenExecutionResult;
import org.apache.maven.execution.MavenExecutionRequest;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.project.MavenProject;
import org.eclipse.aether.RepositorySystemSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class BuildKindTest {

    private static final List<String> VERIFY = List.of("verify");

    private final MavenProject root = project("shop");
    private final MavenProject core = project("core");
    private final MavenProject web = project("web");
    private final List<MavenProject> all = List.of(root, core, web);
    private final MavenExecutionRequest request = new DefaultMavenExecutionRequest();

    BuildKindTest() {
        root.setExecutionRoot(true);
        root.getModules().addAll(List.of("core", "web"));
    }

    @ParameterizedTest
    @CsvSource({
        "-Xmx1500m, 2012",
        "-Xmx2g, 2560",
        "-Xmx1048576k, 1536",
        "-Xmx1073741824, 1536",
        "-Xms1g -Xmx4g -Xmx1g -XX:MaxMetaspaceSize=200m, 1536"
    })
    void theLastHeapOfMavenLimitsABuildThatStaysInIt(String options, long megabytes) {
        BuildKind kind = BuildKind.of(session(all, all), List.of("checkstyle:check"), List.of(options.split(" ")));

        assertEquals(OptionalLong.of(megabytes), kind.highest());
    }

    @Test
    void withoutAHeapOrWithOtherProcessesThereIsNoLimit() {
        assertEquals(OptionalLong.empty(), BuildKind.of(session(all, all), List.of("checkstyle:check"), List.of()).highest());
        assertEquals(OptionalLong.empty(), BuildKind.of(session(all, all), VERIFY, List.of("-Xmx1g")).highest());
    }

    @ParameterizedTest
    @CsvSource({
        "forkCount=4, forkCount=1",
        "parallel=all, parallel=none",
        "argLine=-Xmx4g, argLine=-Xmx512m",
        "argLine=-Xmx4g, argLine=-ea",
        "quarkus.native.enabled=true, quarkus.native.enabled=false",
        "quarkus.native.native-image-xmx=8g, quarkus.native.native-image-xmx=4g",
        "packaging=native, packaging=jar",
        "test=One, test=*",
        "test=One, test=One*",
        "test=One, 'test=One,Two'",
        "it.test=One, it.test=*IT",
        "groups=slow, groups=fast",
        "skipITs=true, skipITs=false"
    })
    void aValueThatChangesTheMemoryMakesAnotherKind(String one, String other) {
        assertNotEquals(kind(), kind(one));
        assertNotEquals(kind(one), kind(other));
    }

    @ParameterizedTest
    @CsvSource({
        "revision=1.0, revision=1.1",
        "build.time=2026-01-01T10:00, build.time=2026-01-02T11:00",
        "deploy.token=abc, deploy.token=def",
        "test=One, test=Two#method",
        "argLine=-Xmx1g -Dtoken=abc, argLine=-Dtoken=def -Xmx1g"
    })
    void aValueThatIsNewInEveryBuildDoesNot(String one, String other) {
        assertNotEquals(kind(), kind(one));
        assertEquals(kind(one), kind(other));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "truce.max-wait=1s",
        "style.color=never",
        "maven.repo.local=/tmp/r",
        "maven.repo.local.tail=/tmp/r",
        "session.rootDirectory=/tmp/shop",
        "session.topDirectory=/tmp/shop",
        "aether.conflictResolver.impl=path",
        "test=*",
        "skipTests=false"
    })
    void aPropertyWithoutEffectOnTheMemoryIsIgnored(String property) {
        assertEquals(kind(), kind(property));
    }

    /** The queue and the files of the peaks show the description. */
    @Test
    void neverContainsAValueThatMayBeSecret() {
        String description = kind(
                        "deploy.token=s3cret",
                        "argLine=-Dpassword=s3cret -Xmx1g",
                        "forkCount=s3cret!",
                        "quarkus.native.additional-build-args=--key \"s3cret\"",
                        "test=s3cret")
                .description();

        assertFalse(description.contains("s3cret"), description);
        assertFalse(description.contains("token"), description);
        assertTrue(description.contains("jvms=[-Xmx1g]"), description);
        assertTrue(description.contains("forkCount=other"), description);
    }

    @Test
    void knowsWhetherTheUnitTestsWereSelected() {
        assertTrue(kind("test=CartTest").runsSelectedTests());
        assertTrue(kind("test=CartTest,OrderTest").runsSelectedTests());
        assertTrue(kind("test=Cart*").runsSelectedTests());
        assertFalse(kind().runsSelectedTests());
        assertFalse(kind("test=**").runsSelectedTests());
        assertFalse(kind("it.test=CartIT").runsSelectedTests(), "all unit tests still run");

        all.get(0).getProperties().setProperty("skipTests", "true");
        assertTrue(kind("test=CartTest").runsSelectedTests(), "also when a module skips its tests");
    }

    @Test
    void testsThatTheProjectSkipsDoNotCountAsTests() {
        BuildKind withTests = kind();
        all.forEach(project -> project.getProperties().setProperty("skipTests", "true"));
        BuildKind without = kind();

        assertTrue(withTests.runsTests());
        assertFalse(without.runsTests());
        assertNotEquals(withTests, without);
        assertTrue(kind("skipTests=false").runsTests(), "the command line goes first");
        assertFalse(kind("skipTests=false", "maven.test.skip=true").runsTests());
    }

    @Test
    void oneModuleWithoutTestsIsAnotherKindToo() {
        BuildKind before = kind();
        core.getProperties().setProperty("maven.test.skip", "true");

        assertTrue(kind().runsTests());
        assertNotEquals(before, kind());
    }

    @Test
    void anotherBuilderCountsAndTheOnesOfMavenDoNot() {
        BuildKind before = kind();
        for (String id : List.of("singlethreaded", "multithreaded")) {
            request.setBuilderId(id);
            assertEquals(before, kind());
        }
        request.setBuilderId("turbo");

        assertNotEquals(before, kind());
    }

    @Test
    void theModulesThatAreBuiltCountAndNotTheWayToSelectThem() {
        BuildKind everything = kind(all, VERIFY);
        request.setSelectedProjects(List.of(":web"));
        BuildKind selected = kind(List.of(web), VERIFY);
        request.setSelectedProjects(List.of());
        request.setResumeFrom(":web");
        BuildKind resumed = kind(List.of(web), VERIFY);
        request.setResumeFrom(":shop");
        BuildKind fromTheStart = kind(all, VERIFY);

        assertEquals(selected, resumed);
        assertEquals(everything, fromTheStart);
        assertNotEquals(everything, selected);
        assertNotEquals(selected, kind(List.of(core), VERIFY));
        assertEquals("acme:shop", selected.project());
    }

    @Test
    void withoutItsModulesAProjectIsAnotherKind() {
        BuildKind everything = kind(all, VERIFY);
        request.setRecursive(false);
        BuildKind alone = BuildKind.of(session(List.of(root), List.of(root)), VERIFY, List.of());

        assertNotEquals(everything, alone);
        assertEquals("acme:shop", alone.project());
    }

    @Test
    void aLongListOfModulesBecomesShort() {
        List<MavenProject> many = IntStream.range(0, 200).mapToObj(number -> project("module-" + number)).toList();
        List<MavenProject> reactor = Stream.concat(all.stream(), many.stream()).toList();
        BuildKind kind = BuildKind.of(session(many, reactor), VERIFY, List.of());
        List<MavenProject> others = new ArrayList<>(many.subList(1, 200));
        others.add(core);

        assertTrue(kind.description().length() < 300, kind.description());
        assertNotEquals(kind, BuildKind.of(session(others, reactor), VERIFY, List.of()));
    }

    @Test
    void theHeapOfMavenItselfCounts() {
        MavenSession session = session(all, all);

        assertNotEquals(
                BuildKind.of(session, VERIFY, List.of("-Xmx1g")), BuildKind.of(session, VERIFY, List.of("-Xmx4g")));
        assertEquals(
                BuildKind.of(session, VERIFY, List.of("-Xmx1g")),
                BuildKind.of(session, VERIFY, List.of("-Xmx1g", "-Dtoken=s3cret")));
    }

    @Test
    void theFullNameOfAGoalMakesNoOtherKind() {
        assertEquals(
                kind(all, List.of("surefire:test@unit")),
                kind(all, List.of("org.apache.maven.plugins:maven-surefire-plugin:3.6.1:test@unit")));
    }

    @Test
    void activeProfilesCountHoweverTheyWereActivated() {
        BuildKind before = kind();
        web.setInjectedProfileIds("acme:web:1", List.of("native"));

        assertNotEquals(before, kind());
    }

    /** Maven makes one up when there is no {@code pom.xml}. */
    @Test
    void aProjectWithoutAReactorIsAKindToo() {
        MavenSession session = session(List.of(web), List.of(web));
        session.setAllProjects(null);

        assertEquals("acme:web", BuildKind.of(session, VERIFY, List.of()).project());
    }

    private BuildKind kind(String... properties) {
        Properties commandLine = new Properties();
        for (String property : properties) {
            int end = property.indexOf('=');
            commandLine.setProperty(property.substring(0, end), property.substring(end + 1));
        }
        request.setUserProperties(commandLine);
        return kind(all, VERIFY);
    }

    private BuildKind kind(List<MavenProject> projects, List<String> goals) {
        return BuildKind.of(session(projects, all), goals, List.of());
    }

    @SuppressWarnings("deprecation")
    private MavenSession session(List<MavenProject> projects, List<MavenProject> reactor) {
        MavenSession session =
                new MavenSession(null, (RepositorySystemSession) null, request, new DefaultMavenExecutionResult());
        session.setProjects(projects);
        session.setAllProjects(reactor);
        return session;
    }

    private static MavenProject project(String name) {
        MavenProject project = new MavenProject();
        project.setGroupId("acme");
        project.setArtifactId(name);
        project.setVersion("1");
        return project;
    }
}

package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Real command lines, each one also run in a copy of the project that does not have the extension. Every version of
 * Maven has options that others reject, so what counts is that both copies do the same.
 */
@EnabledOnOs(OS.LINUX)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Execution(ExecutionMode.CONCURRENT)
class CommandLineIT {

    private static final int COPIES = 3;
    private static final Set<String> ALL = Set.of("", "core", "web", "tools/cli");
    private static final Set<String> NOT_CHECKED = Set.of("?");
    private static final String FULL_ANTRUN = "org.apache.maven.plugins:maven-antrun-plugin:";

    private final Map<String, String> keys = new ConcurrentHashMap<>();
    private final Map<String, String> kinds = new ConcurrentHashMap<>();
    private final BlockingQueue<Copies> free = new LinkedBlockingQueue<>();

    private MavenFixture maven;

    /** One project with the extension and one without. */
    private record Copies(Path with, Path without) {

        List<Path> both() {
            return List.of(with, without);
        }
    }

    private interface Check {
        void of(Copies copies) throws Exception;
    }

    /**
     * @param kind    rows with the same word are builds of the same kind, and all others are not
     * @param modules the directories that the build has for itself while it runs
     */
    private record Row(String kind, Set<String> modules, Map<String, String> environment, List<String> arguments) {

        static Row of(String kind, Set<String> modules, String... arguments) {
            return new Row(kind, modules, Map.of("LC_ALL", "C.UTF-8"), List.of(arguments));
        }

        @Override
        public String toString() {
            return "mvn " + String.join(" ", arguments) + (environment.containsKey("MAVEN_ARGS") ? " (MAVEN_ARGS)" : "");
        }
    }

    static Stream<Row> rows() {
        String cores = Integer.toString(Runtime.getRuntime().availableProcessors());
        Set<String> withoutCli = Set.of("", "core", "web");
        return Stream.of(
                Row.of("initialize", ALL),
                Row.of("initialize", ALL, "initialize"),
                Row.of("several phases", ALL, "validate", "initialize"),
                Row.of("clean", ALL, "clean", "initialize"),
                Row.of("show", ALL, "help:active-profiles", "initialize"),
                Row.of("goal", Set.of(), "antrun:run@ticket"),
                Row.of("goal", Set.of(), FULL_ANTRUN + "run@ticket"),
                Row.of("goal", Set.of(), FULL_ANTRUN + "3.1.0:run@ticket"),
                Row.of("goal and phase", ALL, "antrun:run@ticket", "initialize"),
                Row.of("", Set.of(), "antrun:run"),
                Row.of("", Set.of(), "help:active-profiles"),
                Row.of("core", Set.of("core"), "initialize", "-pl", "core"),
                Row.of("core", Set.of("core"), "initialize", "-pl", ":core"),
                Row.of("core", Set.of("core"), "initialize", "-pl", "./core"),
                Row.of("core", Set.of("core"), "initialize", "--projects=acme:core"),
                Row.of("cli", Set.of("tools/cli"), "initialize", "-pl", "tools/cli"),
                Row.of("without cli", withoutCli, "initialize", "-pl", "!tools/cli"),
                Row.of("without cli", withoutCli, "initialize", "-pl", "-:cli"),
                Row.of("without cli", withoutCli, "initialize", "-pl", "web", "-am"),
                Row.of("core", Set.of("core"), "initialize", "-pl", "core,?nix"),
                Row.of("core and web", Set.of("core", "web"), "initialize", "-pl", "core", "-amd"),
                Row.of("core and web", Set.of("core", "web"), "initialize", "-pl", "core,web"),
                Row.of("root only", Set.of(""), "initialize", "-N"),
                Row.of("resumed", Set.of("web", "tools/cli"), "initialize", "-rf", ":web"),
                Row.of("initialize", ALL, "initialize", "-rf", ":shop"),
                Row.of("core itself", Set.of("core"), "initialize", "-f", "core/pom.xml"),
                Row.of("core itself", Set.of("core"), "initialize", "-f", "core"),
                Row.of("other root", Set.of("other", "core", "web"), "initialize", "-f", "other"),
                Row.of("other root", Set.of("other", "core", "web"), "initialize", "--file", "other/pom.xml"),
                Row.of("threads 2", ALL, "initialize", "-T", "2"),
                Row.of("threads 2", ALL, "initialize", "-T", "2", "-b", "multithreaded"),
                Row.of("initialize", ALL, "initialize", "-b", "singlethreaded"),
                Row.of("threads " + cores, ALL, "initialize", "-T", "1C"),
                Row.of("extra", ALL, "initialize", "-P", "extra"),
                Row.of("extra", ALL, "initialize", "-Pextra,-nix"),
                Row.of("none active", ALL, "initialize", "-P", "!active"),
                Row.of("initialize", ALL, "initialize", "-P", "?nix"),
                Row.of("by property", ALL, "initialize", "-DbyProperty"),
                Row.of("initialize", ALL, "initialize", "-gs", "settings/empty.xml", "-t", "settings/toolchains.xml"),
                Row.of("settings", ALL, "initialize", "-s", "settings/skip.xml"),
                Row.of("initialize", ALL, "initialize", "-o", "-U", "-B", "-ntp", "-nsu"),
                Row.of("initialize", ALL, "initialize", "-q"),
                Row.of("initialize", ALL, "initialize", "-e", "-C"),
                Row.of("initialize", ALL, "initialize", "-fae"),
                Row.of("initialize", ALL, "initialize", "-fn"),
                Row.of("initialize", ALL, "initialize", "-l", "build.log"),
                Row.of("text", ALL, "initialize", "-Dtext=with a space"),
                Row.of("text", ALL, "initialize", "-Dtext=\"quoted\" it's"),
                Row.of("text", ALL, "initialize", "-Dtext=a=b=c"),
                Row.of("text", ALL, "initialize", "-Dtext=a\u00e7\u00facar \u65e5\u672c"),
                Row.of("text", ALL, "initialize", "-Dtext=$HOME * `id` \\ ; #"),
                Row.of("text", ALL, "-D", "text=apart", "initialize"),
                Row.of("text", ALL, "initialize", "-Dtext=" + "long ".repeat(20_000)),
                Row.of("empty text", ALL, "initialize", "-Dtext="),
                Row.of("on", ALL, "initialize", "-Dtext"),
                Row.of("on", ALL, "initialize", "-Dtext=true"),
                Row.of("revision", ALL, "initialize", "-Drevision=1.0"),
                Row.of("revision", ALL, "initialize", "-Drevision=" + System.nanoTime()),
                Row.of("one fork", ALL, "initialize", "-DforkCount=1"),
                Row.of("many forks", ALL, "initialize", "-DforkCount=2C"),
                Row.of("large heap", ALL, "initialize", "-DargLine=-Xmx4g -Dbuild=17"),
                Row.of("large heap", ALL, "initialize", "-DargLine=-Dbuild=18 -Xmx4g"),
                Row.of("one test", ALL, "initialize", "-Dtest=OneTest"),
                Row.of("one test", ALL, "initialize", "-Dtest=OtherTest#method"),
                Row.of("pattern", ALL, "initialize", "-Dtest=One*"),
                Row.of("initialize", ALL, "initialize", "-Dtest=*"),
                Row.of("no tests", ALL, "initialize", "-DskipTests"),
                new Row("extra", ALL, Map.of("MAVEN_ARGS", "-P extra"), List.of("initialize")),
                Row.of("before", ALL, "before:initialize"),
                Row.of("after", ALL, "after:initialize"),
                Row.of("initialize", ALL, "initialize", "--non-interactive", "--color", "never"),
                Row.of("initialize", ALL, "initialize", "--ignore-transitive-repositories"),
                Row.of("", NOT_CHECKED, "nophase"),
                Row.of("", NOT_CHECKED, ":"),
                Row.of("", NOT_CHECKED, FULL_ANTRUN + "3.1.0:nix"),
                Row.of("", NOT_CHECKED, "initialize", "-pl", ":nix"),
                Row.of("", NOT_CHECKED, "initialize", "-f", "nix"),
                Row.of("", NOT_CHECKED, "initialize", "--no-such-option"),
                Row.of("", NOT_CHECKED, "--version"));
    }

    @BeforeAll
    void createProjects(@TempDir Path directory) throws IOException {
        maven = new MavenFixture(directory);
        maven.settings("truce.default-estimate=1M", "truce.reserve=0", "truce.report=off");
        for (int number = 0; number < COPIES; number++) {
            Copies copies = new Copies(shop("with" + number), shop("without" + number));
            Files.delete(copies.without().resolve(".mvn/extensions.xml"));
            addScripts(copies.without());
            free.add(copies);
        }
    }

    private static void addScripts(Path directory) throws IOException {
        Files.writeString(directory.resolve("show.sh"), "printf '<%s>' \"$@\"\n");
        Path script = Files.writeString(directory.resolve("run.sh"), "echo \"$0\" \"$#\"\n");
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-xr-x"));
    }

    @AfterAll
    void closeFixture() throws Exception {
        List<Path> left = PropertyFiles.list(maven.truceHome().resolve("builds"));
        maven.close();
        assertEquals(List.of(), left);
    }

    /** No two builds may use the same project at the same time. */
    private void inCopies(Check check) throws Exception {
        Copies copies = free.take();
        try {
            check.of(copies);
        } finally {
            free.add(copies);
        }
    }

    @ParameterizedTest
    @MethodSource("rows")
    void doesTheSameAsWithoutTheExtension(Row row) throws Exception {
        inCopies(copies -> check(row, copies));
    }

    @ParameterizedTest
    @MethodSource("files")
    void readsArgumentsFromFiles(String file, String content, Row row) throws Exception {
        inCopies(copies -> {
            for (Path project : copies.both()) {
                Files.writeString(project.resolve(file), content);
            }
            try {
                check(row, copies);
            } finally {
                for (Path project : copies.both()) {
                    Files.delete(project.resolve(file));
                }
            }
        });
    }

    static Stream<Arguments> files() {
        return Stream.of(
                Arguments.of(
                        ".mvn/maven.config", "-T\n2\n", Row.of("threads 2", ALL, "initialize")),
                Arguments.of(
                        ".mvn/maven.config", "-Dtext=with a space\n", Row.of("text", ALL, "initialize")),
                Arguments.of(
                        ".mvn/jvm.config", "-Xmx300m -Dtext=x\n", Row.of("other heap", ALL, "initialize")));
    }

    /** Maven makes up a project for goals that need none, such as {@code archetype:generate}. */
    @ParameterizedTest
    @MethodSource("goalsWithoutAProject")
    void worksWithoutAProject(List<String> arguments) throws Exception {
        inCopies(copies -> {
            for (Path project : copies.both()) {
                Files.move(project.resolve("pom.xml"), project.resolve("pom.off"));
            }
            try {
                check(new Row("", NOT_CHECKED, Map.of(), arguments), copies);
            } finally {
                for (Path project : copies.both()) {
                    Files.move(project.resolve("pom.off"), project.resolve("pom.xml"));
                }
            }
        });
    }

    static Stream<List<String>> goalsWithoutAProject() {
        return Stream.of(
                List.of("org.apache.maven.plugins:maven-help-plugin:3.5.1:system", "-q"),
                List.of("org.apache.maven.plugins:maven-help-plugin:3.5.1:help", "package"),
                List.of("package"),
                List.of("clean", "-Drevision=1"),
                List.of());
    }

    /** The jar gives the same arguments to the same program, with and without the way into the control group. */
    @ParameterizedTest
    @MethodSource("commands")
    void aCommandIsTheSameThroughTheJar(List<String> command) throws Exception {
        inCopies(copies -> {
            for (Map<String, String> environment : environments()) {
                MavenFixture.Build alone = maven.launch(copies.without(), environment, command);
                MavenFixture.Build build = maven.run(copies.without(), environment, command);

                assertEquals(alone.exitCode(), build.exitCode(), build.output());
                assertEquals(alone.output(), withoutMessages(build.output()));
            }
        });
    }

    private static String withoutMessages(String output) {
        return output.replaceAll("(?m)^" + Pattern.quote(Messages.PREFIX) + "The command was killed .*\n", "");
    }

    static Stream<List<String>> commands() {
        return Stream.of(
                show("--json", "run", "--", "-h", "--help", "-jar", "-Dtruce.mode=off"),
                show("", "", " ", "a  b", "it's", "\"quoted\"", "\\", "\\n"),
                show("two\nlines\n", "tab\t", "\r"),
                show("$HOME", "$(id)", "`id`", "$$", "${PATH}", "%s", "!!", "~"),
                show("*", "?", "[a-z]", "{a,b}", "@pom.xml", "#", ";", "&&", "|", ">x"),
                show("a\u00e7\u00facar", "\u65e5\u672c", "\ud83d\ude80"),
                show("long ".repeat(25_000)),
                show(Stream.generate(() -> "word").limit(100_000).toArray(String[]::new)),
                List.of("./run.sh", "--", ""),
                List.of("tools/../run.sh"),
                List.of("false"),
                List.of("sh", "-c", "exit 77"),
                List.of("sh", "-c", "kill -9 $$"),
                List.of("env", "-i", "sh", "-c", "echo $HOME"));
    }

    private static List<String> show(String... arguments) {
        return Stream.concat(Stream.of("sh", "show.sh"), Stream.of(arguments)).toList();
    }

    /** A shell says the same with the same exit codes, but nobody waits in the queue for this. */
    @ParameterizedTest
    @CsvSource({"cd, 127", "nix, 127", "./nix, 127", "/nix/nix, 127", "'', 127", "--json, 127", "./core, 126", "./pom.xml, 126"})
    void aCommandThatCannotStartSaysWhy(String program, int exitCode) throws Exception {
        inCopies(copies -> {
            for (Map<String, String> environment : environments()) {
                MavenFixture.Build build =
                        maven.run(copies.without(), environment, List.of(program, "--token=s3cret"));

                assertEquals(exitCode, build.exitCode(), build.output());
                assertFalse(build.output().contains("s3cret"), build.output());
            }
        });
    }

    private static List<Map<String, String>> environments() {
        Map<String, String> plain = Map.of("LC_ALL", "C.UTF-8", "PATH", "/usr/bin:/bin:.");
        String systemd = System.getenv(MavenFixture.SYSTEMD);
        if (systemd == null) {
            return List.of(plain);
        }
        Map<String, String> grouped = new HashMap<>(plain);
        grouped.put(MavenFixture.SYSTEMD, systemd);
        return List.of(plain, grouped);
    }

    private void check(Row row, Copies copies) throws Exception {
        MavenFixture.Build plain = maven.maven(copies.without(), row.environment(), row.arguments());
        MavenFixture.Build build = maven.maven(copies.with(), row.environment(), row.arguments());
        assertAll(
                () -> assertEquals(plain.exitCode(), build.exitCode(), build.output()),
                () -> assertEquals(comparable(plain.awaitEnd()), comparable(build.awaitEnd())));

        Optional<Ticket> ticket = ticket(copies.with());
        if (build.exitCode() == 0 && !row.modules().equals(NOT_CHECKED)) {
            assertEquals(!row.kind().isEmpty(), ticket.isPresent());
        }
        if (ticket.isEmpty() || row.kind().isEmpty()) {
            return;
        }
        assertEquals(new TreeSet<>(row.modules()), modules(ticket.get(), copies.with()));
        assertEquals(keys.computeIfAbsent(row.kind(), kind -> ticket.get().kind()), ticket.get().kind(), "stable");
        assertEquals(row.kind(), kinds.computeIfAbsent(ticket.get().kind(), key -> row.kind()), "a kind of its own");
        assertFalse(Files.readString(peaks(ticket.get())).contains("$HOME"));
    }

    private Path peaks(Ticket ticket) {
        return maven.truceHome().resolve("peaks").resolve(ticket.kind() + PropertyFiles.SUFFIX);
    }

    private static TreeSet<String> modules(Ticket ticket, Path with) throws IOException {
        Path root = with.toRealPath();
        return ticket.outputs().stream()
                .map(output -> root.relativize(Path.of(output)).toString())
                .collect(Collectors.toCollection(TreeSet::new));
    }

    /** The build copied all tickets while it ran, also the ones of the builds that ran beside it. */
    private static Optional<Ticket> ticket(Path with) throws IOException {
        Optional<Ticket> ticket = Optional.empty();
        for (Path file : PropertyFiles.list(with.resolve("tickets"))) {
            Optional<Ticket> copy = Ticket.from(PropertyFiles.read(file));
            Files.delete(file);
            if (copy.isPresent() && copy.get().workplace().directory().equals(with.toRealPath().toString())) {
                ticket = copy;
            }
        }
        return ticket;
    }

    /**
     * Everything but the times, the name of the directory and the order, which is not the same with threads. Maven 4 has
     * one line more when it reads any core extension.
     */
    private static String comparable(String output) {
        return output.lines()
                .filter(line -> !line.contains("Total time:") && !line.contains("Finished at:"))
                .filter(line -> !line.contains(" auto-discovered prefixes for remote repository "))
                .map(line -> line.replaceAll("\\[ *[\\d.:]+ (s|min|ms)\\]", "[time]"))
                .map(line -> line.replaceAll("/without(\\d)", "/with$1"))
                .map(line -> line.replaceAll("\\[\\d/\\d\\]", "[module]"))
                .sorted()
                .collect(Collectors.joining("\n"));
    }

    private Path shop(String name) throws IOException {
        Path shop = maven.project(name, "");
        Path tickets = Files.createDirectories(shop.resolve("tickets"));
        Files.writeString(shop.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>acme</groupId>
                  <artifactId>shop</artifactId>
                  <version>1.0.0</version>
                  <packaging>pom</packaging>
                  <modules>
                    <module>core</module>
                    <module>web</module>
                    <module>tools/cli</module>
                  </modules>
                  <build>
                    <defaultGoal>initialize</defaultGoal>
                    <plugins>
                      <plugin>
                        <artifactId>maven-antrun-plugin</artifactId>
                        <version>3.1.0</version>
                        <executions>
                          <execution>
                            <id>ticket</id>
                            <phase>initialize</phase>
                            <goals><goal>run</goal></goals>
                            <configuration>
                              <target>
                                <exec executable="sh">
                                  <arg value="-c"/>
                                  <arg value="cp ${user.home}/.m2/mvn-truce/builds/*.properties %s 2>/dev/null; true"/>
                                </exec>
                              </target>
                            </configuration>
                          </execution>
                        </executions>
                      </plugin>
                      <plugin>
                        <artifactId>maven-clean-plugin</artifactId>
                        <version>3.4.1</version>
                      </plugin>
                      <plugin>
                        <artifactId>maven-help-plugin</artifactId>
                        <version>3.5.1</version>
                      </plugin>
                    </plugins>
                  </build>
                  <profiles>
                    <profile><id>active</id><activation><activeByDefault>true</activeByDefault></activation></profile>
                    <profile><id>extra</id></profile>
                    <profile>
                      <id>property</id>
                      <activation><property><name>byProperty</name></property></activation>
                    </profile>
                  </profiles>
                </project>
                """.formatted(tickets));
        module(shop, "core", "");
        module(shop, "web", """
                <dependencies>
                  <dependency>
                    <groupId>acme</groupId>
                    <artifactId>core</artifactId>
                    <version>1.0.0</version>
                    <type>pom</type>
                  </dependency>
                </dependencies>
                """);
        module(shop, "tools/cli", "");
        module(shop, "other", "<modules><module>../core</module><module>../web</module></modules>");
        Path settings = Files.createDirectories(shop.resolve("settings"));
        Files.writeString(settings.resolve("empty.xml"), "<settings/>");
        Files.writeString(settings.resolve("toolchains.xml"), "<toolchains/>");
        Files.writeString(settings.resolve("skip.xml"), """
                <settings>
                  <profiles>
                    <profile><id>skip</id><properties><skipTests>true</skipTests></properties></profile>
                  </profiles>
                  <activeProfiles><activeProfile>skip</activeProfile></activeProfiles>
                </settings>
                """);
        return shop;
    }

    private static void module(Path shop, String path, String content) throws IOException {
        Path module = Files.createDirectories(shop.resolve(path));
        List<String> up = new ArrayList<>();
        Path.of(path).forEach(part -> up.add(".."));
        Files.writeString(module.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <parent>
                    <groupId>acme</groupId>
                    <artifactId>shop</artifactId>
                    <version>1.0.0</version>
                    <relativePath>%s/pom.xml</relativePath>
                  </parent>
                  <artifactId>%s</artifactId>
                  <packaging>pom</packaging>
                  %s
                </project>
                """.formatted(String.join("/", up), module.getFileName(), content));
    }
}

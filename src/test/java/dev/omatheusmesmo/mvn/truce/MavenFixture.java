package dev.omatheusmesmo.mvn.truce;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Projects built by real Maven processes that share one home, like the terminals of one user. The environment starts
 * empty, so the agent or CI that runs these tests is not detected by the builds. The builds use a control group of their
 * own, never the one of the user who runs the tests.
 */
final class MavenFixture implements AutoCloseable {

    static final String SYSTEMD = "XDG_RUNTIME_DIR";

    private static final long TIMEOUT_SECONDS = 120;

    private final Path directory;
    private final Path home;
    private final String group;
    private final List<Process> started = new ArrayList<>();

    MavenFixture(Path directory) throws IOException {
        this.directory = directory;
        this.home = Files.createDirectories(directory.resolve("home"));
        this.group = "mvntruceit" + ProcessHandle.current().pid() + Long.toString(System.nanoTime(), Character.MAX_RADIX);
        settings();
    }

    /** What the file of the user contains, always with the control group of these tests. */
    void settings(String... lines) throws IOException {
        Files.createDirectories(truceHome());
        Files.writeString(
                truceHome().resolve("truce.properties"), "truce.group=" + group + "\n" + String.join("\n", lines));
    }

    String slice() {
        return "app-" + group + ".slice";
    }

    /** Stops what is still running and removes the control group, which exists only after a build with systemd. */
    @Override
    public void close() throws IOException, InterruptedException {
        for (Process process : started) {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly().waitFor();
        }
        if (System.getenv(SYSTEMD) != null) {
            systemd("stop", slice());
            systemd("revert", slice());
        }
    }

    static void systemd(String... arguments) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("systemctl", "--user", "--quiet"));
        command.addAll(List.of(arguments));
        new ProcessBuilder(command)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
                .waitFor();
    }

    Path truceHome() {
        return home.resolve(".m2/mvn-truce");
    }

    /** A project whose only step runs the given Ant tasks. */
    Path project(String name, String tasks) throws IOException {
        Path project = Files.createDirectories(directory.resolve(name));
        Files.createDirectories(project.resolve(".mvn"));
        Files.writeString(project.resolve(".mvn/extensions.xml"), """
                <extensions>
                  <extension>
                    <groupId>dev.omatheusmesmo</groupId>
                    <artifactId>mvn-truce</artifactId>
                    <version>%s</version>
                  </extension>
                </extensions>
                """.formatted(required("it.version")));
        Files.writeString(project.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>dev.omatheusmesmo.fixture</groupId>
                  <artifactId>%s</artifactId>
                  <version>1.0.0</version>
                  <packaging>pom</packaging>
                  <build>
                    <plugins>
                      <plugin>
                        <artifactId>maven-antrun-plugin</artifactId>
                        <version>3.1.0</version>
                        <executions>
                          <execution>
                            <phase>validate</phase>
                            <goals><goal>run</goal></goals>
                            <configuration><target>%s</target></configuration>
                          </execution>
                        </executions>
                      </plugin>
                    </plugins>
                  </build>
                </project>
                """.formatted(name, tasks));
        return project;
    }

    /** A project with one JUnit test, which Surefire runs in a JVM of its own. */
    Path projectWithTest(String name, String statement) throws IOException {
        Path project = project(name, "");
        Files.writeString(project.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>dev.omatheusmesmo.fixture</groupId>
                  <artifactId>%s</artifactId>
                  <version>1.0.0</version>
                  <properties>
                    <maven.compiler.release>17</maven.compiler.release>
                    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
                  </properties>
                  <dependencies>
                    <dependency>
                      <groupId>org.junit.jupiter</groupId>
                      <artifactId>junit-jupiter</artifactId>
                      <version>%s</version>
                      <scope>test</scope>
                    </dependency>
                  </dependencies>
                  <build>
                    <plugins>
                      <plugin>
                        <artifactId>maven-compiler-plugin</artifactId>
                        <version>3.14.1</version>
                      </plugin>
                      <plugin>
                        <artifactId>maven-surefire-plugin</artifactId>
                        <version>%s</version>
                      </plugin>
                    </plugins>
                  </build>
                </project>
                """.formatted(name, required("it.junit.version"), required("it.surefire.version")));
        Path tests = Files.createDirectories(project.resolve("src/test/java"));
        Files.writeString(tests.resolve("ForkTest.java"), """
                import java.nio.file.Files;
                import java.nio.file.Path;

                class ForkTest {

                    @org.junit.jupiter.api.Test
                    void run() throws Exception {
                        %s
                    }
                }
                """.formatted(statement));
        return project;
    }

    Build start(Path project, Map<String, String> environment, List<String> arguments) throws IOException {
        return start(List.of(), project, environment, arguments);
    }

    /** @param wrapper a command that runs Maven, such as one that makes a sandbox */
    Build start(List<String> wrapper, Path project, Map<String, String> environment, List<String> arguments)
            throws IOException {
        List<String> command = new ArrayList<>(wrapper);
        command.addAll(command());
        command.addAll(arguments);
        command.add("compile");
        return launch(project, environment, command);
    }

    /** The same with the error stream apart, as {@code mvn compile | tail} sees it. */
    Build startWithErrorsApart(Path project, Map<String, String> environment, List<String> arguments)
            throws IOException {
        List<String> command = new ArrayList<>(command());
        command.addAll(arguments);
        command.add("compile");
        return launch(project, environment, command, Files.createTempFile(directory, "errors", ".log"));
    }

    /**
     * What a script gets from {@code VERSION=$(mvn -q help:evaluate ...)}, with the messages apart.
     *
     * @param arguments more goals and options, which come first
     */
    Build evaluateVersion(Path project, Map<String, String> environment, List<String> arguments) throws IOException {
        List<String> command = new ArrayList<>(command());
        command.addAll(arguments);
        command.addAll(List.of("--quiet", "help:evaluate", "-Dexpression=project.version", "-DforceStdout"));
        return launch(project, environment, command, Files.createTempFile(directory, "errors", ".log"));
    }

    /** Runs Maven in a process that stays, like the server of an IDE. */
    Build startServer(Path project, List<String> arguments) throws IOException {
        Path maven = Path.of(required("it.maven.home"));
        Path classworlds;
        try (Stream<Path> boot = Files.list(maven.resolve("boot"))) {
            classworlds = boot.filter(file -> file.toString().endsWith(".jar")).findFirst().orElseThrow();
        }
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-cp",
                Path.of(URI.create(MavenServer.class.getProtectionDomain().getCodeSource().getLocation().toString()))
                        + File.pathSeparator + classworlds,
                "-Dclassworlds.conf=" + maven.resolve("bin/m2.conf"),
                "-Dmaven.home=" + maven,
                "-Dlibrary.jansi.path=" + maven.resolve("lib/jansi-native"),
                "-Dmaven.mainClass=org.apache.maven.cling.MavenCling",
                "-Dmaven.multiModuleProjectDirectory=" + project,
                "-Duser.home=" + home,
                MavenServer.class.getName()));
        command.addAll(command().subList(1, command().size()));
        command.addAll(arguments);
        return launch(project, Map.of(), command);
    }

    /** Runs a command through the jar alone, as somebody without Maven would. */
    Build run(Path directory, Map<String, String> environment, List<String> command) throws IOException {
        List<String> arguments = new ArrayList<>(List.of("run", "--"));
        arguments.addAll(command);
        return jar(directory, environment, arguments);
    }

    Build jar(Path directory, Map<String, String> environment, List<String> arguments) throws IOException {
        return jar(Path.of(required("it.jar")), directory, environment, arguments);
    }

    Build jar(Path jar, Path directory, Map<String, String> environment, List<String> arguments) throws IOException {
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-Duser.home=" + home,
                "-jar",
                jar.toString()));
        command.addAll(arguments);
        return launch(directory, environment, command);
    }

    /** Maven with exactly these arguments, besides the ones that say where its repository is. */
    Build maven(Path project, Map<String, String> environment, List<String> arguments) throws IOException {
        List<String> command = new ArrayList<>(command());
        command.addAll(arguments);
        return launch(project, environment, command);
    }

    Build runMaven(Path project, Map<String, String> environment, String goal) throws IOException {
        List<String> arguments = new ArrayList<>(command());
        arguments.add(goal);
        return run(project, environment, arguments);
    }

    /** Runs a command as it is. */
    Build launch(Path workingDirectory, Map<String, String> environment, List<String> command)
            throws IOException {
        return launch(workingDirectory, environment, command, null);
    }

    /** @param errors where the error stream goes, or null to keep both streams together */
    private Build launch(Path workingDirectory, Map<String, String> environment, List<String> command, Path errors)
            throws IOException {
        Path log = Files.createTempFile(directory, "build", ".log");
        ProcessBuilder builder = new ProcessBuilder(command)
                .directory(workingDirectory.toFile())
                .redirectOutput(log.toFile());
        if (errors == null) {
            builder.redirectErrorStream(true);
        } else {
            builder.redirectError(errors.toFile());
        }
        builder.environment().clear();
        builder.environment().put("PATH", "/usr/bin:/bin");
        builder.environment().put("JAVA_HOME", System.getProperty("java.home"));
        builder.environment().put("MAVEN_OPTS", "-Xmx256m -Duser.home=" + home);
        builder.environment().putAll(environment);
        Process process = builder.start();
        started.add(process);
        return new Build(process, log, errors == null ? log : errors);
    }

    static List<String> command() {
        return List.of(
                Path.of(required("it.maven.home"), "bin/mvn").toString(),
                "--batch-mode",
                "--no-transfer-progress",
                "-Dstyle.color=never",
                "-Dmaven.repo.local=" + required("it.repository"),
                "-Dmaven.repo.local.tail=" + required("it.repository.tail"),
                "-Dmaven.repo.local.tail.ignoreAvailability=true");
    }

    private static String required(String property) {
        String value = System.getProperty(property);
        if (value == null) {
            throw new IllegalStateException("Missing system property " + property + "; run the tests through mvn verify");
        }
        return value;
    }

    record Build(Process process, Path log, Path errorLog) {

        String output() throws IOException {
            return Files.readString(log);
        }

        String errors() throws IOException {
            return Files.readString(errorLog);
        }

        int exitCode() throws IOException, InterruptedException {
            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IllegalStateException("Build timed out: " + output());
            }
            return process.exitValue();
        }

        String awaitEnd() throws IOException, InterruptedException {
            exitCode();
            return output();
        }

        void awaitOutput(String expected) throws IOException, InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
            while (!output().contains(expected)) {
                if (System.nanoTime() > deadline) {
                    throw new IllegalStateException("Never printed '" + expected + "': " + output());
                }
                Thread.sleep(100);
            }
        }
    }
}

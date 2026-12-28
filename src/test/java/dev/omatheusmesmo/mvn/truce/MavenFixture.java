package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Projects built by real Maven processes that share one home, like the terminals of one user. The environment starts
 * empty, so the agent or CI that runs these tests is not detected by the builds.
 */
final class MavenFixture {

    private static final long TIMEOUT_SECONDS = 120;

    private final Path directory;
    private final Path home;

    MavenFixture(Path directory) throws IOException {
        this.directory = directory;
        this.home = Files.createDirectories(directory.resolve("home"));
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

    Build start(Path project, Map<String, String> environment, List<String> arguments) throws IOException {
        List<String> command = new ArrayList<>(command());
        command.addAll(arguments);
        command.add("validate");
        Path log = Files.createTempFile(directory, "build", ".log");
        ProcessBuilder builder = new ProcessBuilder(command)
                .directory(project.toFile())
                .redirectErrorStream(true)
                .redirectOutput(log.toFile());
        builder.environment().clear();
        builder.environment().put("PATH", "/usr/bin:/bin");
        builder.environment().put("JAVA_HOME", System.getProperty("java.home"));
        builder.environment().put("MAVEN_OPTS", "-Xmx256m -Duser.home=" + home);
        builder.environment().putAll(environment);
        return new Build(builder.start(), log);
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

    record Build(Process process, Path log) {

        String output() throws IOException {
            return Files.readString(log);
        }

        int exitCode() throws IOException, InterruptedException {
            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IllegalStateException("Build timed out: " + output());
            }
            return process.exitValue();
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

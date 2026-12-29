package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Tells a process that ends with its build from one that stays. IntelliJ IDEA, Eclipse and the Java extension of VS
 * Code load core extensions into a server of their own, only to read projects, and never say that a build has ended.
 * The Maven daemon and the Maven shell run many builds.
 */
final class MavenProcess {

    /** The main classes of the {@code mvn} script, of a run configuration in IntelliJ IDEA and of older wrappers. */
    private static final Set<String> LAUNCHERS = Set.of(
            "org.codehaus.plexus.classworlds.launcher.Launcher",
            "org.codehaus.classworlds.Launcher",
            "org.apache.maven.wrapper.MavenWrapperMain");

    /** What those start for {@code mvn}. The daemon and the shell use the same launcher for other programs. */
    private static final Set<String> PROGRAMS =
            Set.of("org.apache.maven.cli.MavenCli", "org.apache.maven.cling.MavenCling");

    /** For example {@code main is org.apache.maven.cli.MavenCli from plexus.core}. */
    private static final Pattern PROGRAM = Pattern.compile("main is (\\S+) from .*");

    private MavenProcess() {
    }

    static boolean endsWithTheBuild(Properties system) {
        String command = system.getProperty("sun.java.command", "");
        return LAUNCHERS.contains(command.split(" ", 2)[0])
                && configured(system.getProperty("classworlds.conf", "")).filter(PROGRAMS::contains).isPresent()
                && Optional.ofNullable(system.getProperty("maven.mainClass")).stream().allMatch(PROGRAMS::contains);
    }

    private static Optional<String> configured(String file) {
        try (Stream<String> lines = Files.lines(Path.of(file))) {
            return lines.map(line -> PROGRAM.matcher(line.trim()))
                    .filter(Matcher::matches)
                    .map(program -> program.group(1))
                    .findFirst();
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }
}

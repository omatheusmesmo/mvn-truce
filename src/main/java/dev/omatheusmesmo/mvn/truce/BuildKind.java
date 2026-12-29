package dev.omatheusmesmo.mvn.truce;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Properties;
import java.util.TreeSet;
import java.util.UUID;

import org.apache.maven.execution.MavenExecutionRequest;
import org.apache.maven.project.MavenProject;

/**
 * What makes two builds need a similar amount of memory. It has no path, so all worktrees of a project share what was
 * learned.
 *
 * @param runsTests   whether the build starts test JVMs, which usually need most of the memory
 * @param longRunning whether this is a development mode, whose memory grows for hours and tells nothing about a build
 */
record BuildKind(String project, String description, boolean runsTests, boolean longRunning) {

    /** The same for two builds of one kind, and safe as the name of a file. */
    String key() {
        return UUID.nameUUIDFromBytes((project + "\n" + description).getBytes(StandardCharsets.UTF_8)).toString();
    }

    static BuildKind of(MavenProject project, MavenExecutionRequest request, List<String> goals) {
        String tests = tests(request.getUserProperties());
        String description = "goals=" + goals
                + " projects=" + sorted(request.getSelectedProjects())
                + " also=" + request.getMakeBehavior()
                + " profiles=" + profiles(project, request)
                + " threads=" + request.getDegreeOfConcurrency()
                + " tests=" + tests;
        return new BuildKind(
                project.getGroupId() + ":" + project.getArtifactId(),
                description,
                !tests.equals("none") && Goals.runTests(goals),
                Goals.longRunning(goals));
    }

    /** Also the ones that a property, a file or the JDK activates, in the project or one of its parents. */
    private static TreeSet<String> profiles(MavenProject project, MavenExecutionRequest request) {
        TreeSet<String> profiles = sorted(request.getActiveProfiles());
        project.getInjectedProfileIds().values().forEach(profiles::addAll);
        return profiles;
    }

    private static String tests(Properties properties) {
        if (enabled(properties, "skipTests") || enabled(properties, "maven.test.skip")) {
            return "none";
        }
        return properties.containsKey("test") || properties.containsKey("it.test") ? "some" : "all";
    }

    private static boolean enabled(Properties properties, String name) {
        String value = properties.getProperty(name);
        return value != null && !value.equalsIgnoreCase("false");
    }

    private static TreeSet<String> sorted(List<String> values) {
        return values == null ? new TreeSet<>() : new TreeSet<>(values);
    }
}

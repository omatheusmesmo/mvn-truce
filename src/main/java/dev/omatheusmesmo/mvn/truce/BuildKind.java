package dev.omatheusmesmo.mvn.truce;

import java.util.List;
import java.util.Properties;
import java.util.TreeSet;

import org.apache.maven.execution.MavenExecutionRequest;
import org.apache.maven.project.MavenProject;

/**
 * What makes two builds need a similar amount of memory. It has no path, so all worktrees of a project share what was
 * learned.
 *
 * @param runsTests whether the build starts test JVMs, which usually need most of the memory
 */
record BuildKind(String project, String description, boolean runsTests) {

    static BuildKind of(MavenProject project, MavenExecutionRequest request) {
        String tests = tests(request.getUserProperties());
        String description = "goals=" + request.getGoals()
                + " projects=" + sorted(request.getSelectedProjects())
                + " also=" + request.getMakeBehavior()
                + " profiles=" + sorted(request.getActiveProfiles())
                + " threads=" + request.getDegreeOfConcurrency()
                + " tests=" + tests;
        return new BuildKind(
                project.getGroupId() + ":" + project.getArtifactId(),
                description,
                !tests.equals("none") && Goals.runTests(request.getGoals()));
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

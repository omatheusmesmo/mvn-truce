package dev.omatheusmesmo.mvn.truce;

import java.util.List;
import java.util.Properties;
import java.util.Set;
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

    private static final Set<String> TEST_PHASES = Set.of(
            "test",
            "prepare-package",
            "package",
            "pre-integration-test",
            "integration-test",
            "post-integration-test",
            "verify",
            "install",
            "deploy");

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
                !tests.equals("none") && request.getGoals().stream().anyMatch(BuildKind::isTest));
    }

    /** Whether these goals write build output until they end. A development mode stays open for hours instead. */
    static boolean writesOutput(List<String> goals) {
        return goals.stream().noneMatch(goal -> goal.endsWith(":dev") || goal.endsWith(":run"))
                && goals.stream().anyMatch(goal -> !goal.contains(":") && !goal.equals("validate"));
    }

    private static boolean isTest(String goal) {
        return TEST_PHASES.contains(goal) || goal.endsWith(":test") || goal.endsWith(":integration-test");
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

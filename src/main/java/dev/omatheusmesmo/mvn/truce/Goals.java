package dev.omatheusmesmo.mvn.truce;

import java.util.List;
import java.util.Set;

/** What the goals of a command line tell before any of them runs. */
final class Goals {

    /** Plugins that write to the output directory when they are called without a phase. */
    private static final Set<String> WRITING_PLUGINS = Set.of(
            "clean",
            "compiler",
            "resources",
            "surefire",
            "failsafe",
            "jar",
            "war",
            "ear",
            "ejb",
            "source",
            "shade",
            "assembly");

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

    private Goals() {
    }

    static boolean writeOutput(List<String> goals) {
        return goals.stream()
                .anyMatch(goal -> isPhase(goal) ? !goal.equals("validate") : WRITING_PLUGINS.contains(prefix(goal)));
    }

    /** Whether the build is a development mode, which stays open for hours. */
    static boolean longRunning(List<String> goals) {
        return goals.stream().map(Goals::withoutExecution).anyMatch(goal -> goal.endsWith(":dev") || goal.endsWith(":run"));
    }

    static boolean runTests(List<String> goals) {
        return goals.stream()
                .map(Goals::withoutExecution)
                .anyMatch(goal -> TEST_PHASES.contains(goal)
                        || goal.endsWith(":test")
                        || goal.endsWith(":integration-test"));
    }

    /** The short name of a plugin, such as {@code compiler} for {@code maven-compiler-plugin}. */
    static String shortName(String plugin) {
        return plugin.replaceAll("^maven-|-maven-plugin$|-plugin$", "");
    }

    private static boolean isPhase(String goal) {
        return !goal.contains(":");
    }

    /** A goal is {@code prefix:goal} or {@code groupId:artifactId[:version]:goal}. */
    private static String prefix(String goal) {
        String[] parts = goal.split(":");
        return parts.length == 2 ? parts[0] : shortName(parts[1]);
    }

    private static String withoutExecution(String goal) {
        int execution = goal.indexOf('@');
        return execution < 0 ? goal : goal.substring(0, execution);
    }
}

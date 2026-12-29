package dev.omatheusmesmo.mvn.truce;

import java.util.List;
import java.util.Map;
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

    /**
     * Goals that show something about the project and write nothing to it. Only the ones that are known to be small
     * belong here, because they do not wait for memory.
     */
    private static final Map<String, Set<String>> LIGHT_GOALS = Map.of(
            "help",
            Set.of(
                    "active-profiles",
                    "all-profiles",
                    "describe",
                    "effective-pom",
                    "effective-settings",
                    "evaluate",
                    "help",
                    "system"),
            "versions",
            Set.of(
                    "display-dependency-updates",
                    "display-extension-updates",
                    "display-parent-updates",
                    "display-plugin-updates",
                    "display-property-updates"),
            "dependency",
            Set.of("build-classpath", "display-ancestors", "list", "list-repositories", "tree"));

    /** Most plugins with a goal {@code run} start an application that stays open. */
    private static final Set<String> PLUGINS_THAT_RUN_AND_END = Set.of("antrun", "invoker", "rewrite");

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

    /** Whether the build only shows something, so it needs neither memory worth waiting for nor a directory. */
    static boolean light(List<String> goals) {
        return goals.stream()
                .allMatch(goal -> isPhase(goal)
                        ? goal.equals("validate")
                        : LIGHT_GOALS.getOrDefault(prefix(goal), Set.of()).contains(name(goal)));
    }

    /** Whether the build is a development mode, which stays open for hours. */
    static boolean longRunning(List<String> goals) {
        return goals.stream()
                .filter(goal -> !isPhase(goal))
                .anyMatch(goal -> name(goal).equals("dev")
                        || name(goal).equals("run") && !PLUGINS_THAT_RUN_AND_END.contains(prefix(goal)));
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

    private static String name(String goal) {
        String full = withoutExecution(goal);
        return full.substring(full.lastIndexOf(':') + 1);
    }

    private static String withoutExecution(String goal) {
        int execution = goal.indexOf('@');
        return execution < 0 ? goal : goal.substring(0, execution);
    }
}

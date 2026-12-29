package dev.omatheusmesmo.mvn.truce;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.Properties;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * What the properties of a command line say about the memory of a build. Their values can be secrets or new each time,
 * so the text about them has a value only for the properties that are known here, and for memory options of a JVM. The
 * names of all others count as one hash, because a property that nobody knows can still turn on a larger build.
 */
final class MemoryProperties {

    private static final Pattern KNOWN = Pattern.compile("(surefire\\.|failsafe\\.)?"
            + "(forkCount|forkMode|reuseForks|parallel|threadCount\\w*|perCoreThreadCount|useUnlimitedThreads)"
            + "|groups|excludedGroups|packaging|native"
            + "|junit\\.jupiter\\.execution\\.parallel\\..+"
            + "|maven\\.compiler\\.(fork|maxmem|meminitial)"
            + "|quarkus\\.(native|package)\\..+");
    private static final Pattern HARMLESS = Pattern.compile("[\\w.,:/%+-]{0,80}");
    private static final Pattern JVM_MEMORY = Pattern.compile("-Xm[sx]\\d+[kKmMgG]?\\b"
            + "|-XX:(Max|Initial|Min)(HeapSize|RAM|RAMPercentage|MetaspaceSize|DirectMemorySize)=[\\d.]+[kKmMgG]?\\b");

    /** They say where things are or how the output looks, or Maven sets them itself. */
    private static final Pattern WITHOUT_EFFECT = Pattern.compile("truce\\..+|style\\.color|maven\\.repo\\.local.*"
            + "|aether\\..+|session\\.(rootDirectory|topDirectory)|maven\\.cache\\.config"
            + "|maven\\.multiModuleProjectDirectory");

    private static final String SKIP_TESTS = "skipTests";
    private static final String SKIP_TEST_CLASSES = "maven.test.skip";
    private static final String TEST = "test";
    private static final String INTEGRATION_TEST = "it.test";
    private static final Collection<String> TESTS =
            List.of(SKIP_TESTS, SKIP_TEST_CLASSES, TEST, INTEGRATION_TEST);

    static final String NO_TESTS = "none";

    private MemoryProperties() {
    }

    static String describe(Properties commandLine) {
        TreeMap<String, String> known = new TreeMap<>();
        TreeMap<String, String> options = new TreeMap<>();
        TreeSet<String> others = new TreeSet<>();
        for (String name : commandLine.stringPropertyNames()) {
            String value = commandLine.getProperty(name);
            String jvm = jvmOptions(List.of(value));
            if (!jvm.isEmpty()) {
                options.put(name, jvm);
            } else if (KNOWN.matcher(name).matches()) {
                known.put(name, HARMLESS.matcher(value).matches() ? value : "other");
            } else if (!TESTS.contains(name) && !WITHOUT_EFFECT.matcher(name).matches()) {
                others.add(isSwitch(value) ? name + "=" + value : name);
            }
        }
        return "properties=" + known + " jvms=" + options.values() + " others=" + hash(others);
    }

    /** Only the options that size a JVM, so nothing else of a text that may contain secrets. */
    static String jvmOptions(List<String> arguments) {
        return arguments.stream()
                .flatMap(argument -> JVM_MEMORY.matcher(argument).results())
                .map(MatchResult::group)
                .collect(Collectors.joining(" "));
    }

    /**
     * Which tests run: {@link #NO_TESTS}, or a word about the unit tests and one about the integration tests.
     *
     * @param projects the properties of the modules, which also have the ones of their parents, profiles and settings
     */
    static String tests(Properties commandLine, List<Properties> projects) {
        long skipping = projects.stream().filter(project -> skipsTests(commandLine, project)).count();
        if (skipping > 0 && skipping == projects.size()) {
            return NO_TESTS;
        }
        return (skipping > 0 ? "part of " : "") + selection(commandLine.getProperty(TEST)) + "/"
                + selection(commandLine.getProperty(INTEGRATION_TEST));
    }

    private static boolean skipsTests(Properties commandLine, Properties project) {
        return List.of(SKIP_TESTS, SKIP_TEST_CLASSES).stream()
                .anyMatch(name -> Boolean.parseBoolean(commandLine.getProperty(name, project.getProperty(name))));
    }

    /** How many tests a value can select, since every single test as a kind of its own would never be learned. */
    private static String selection(String value) {
        if (value == null || value.matches("[*/]*")) {
            return "all";
        }
        if (value.matches(".*[*?!%].*")) {
            return "pattern";
        }
        return value.contains(",") ? "list" : "one";
    }

    private static boolean isSwitch(String value) {
        return value.isEmpty() || value.equalsIgnoreCase("true") || value.equalsIgnoreCase("false");
    }

    static String hash(Collection<String> values) {
        return values.isEmpty()
                ? "none"
                : UUID.nameUUIDFromBytes(String.join("\n", values).getBytes(StandardCharsets.UTF_8)).toString();
    }
}

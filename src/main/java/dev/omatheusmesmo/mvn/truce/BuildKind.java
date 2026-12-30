package dev.omatheusmesmo.mvn.truce;

import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.apache.maven.execution.MavenExecutionRequest;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.project.MavenProject;

/**
 * What makes two builds need a similar amount of memory. It has no path, so all worktrees of a project share what was
 * learned.
 *
 * @param modules     how many the whole project has, also when the build is only about some of them
 * @param runsTests   whether the build starts test JVMs, which usually need most of the memory
 * @param longRunning whether this is a development mode, whose memory grows for hours and tells nothing about a build
 */
record BuildKind(String project, int modules, String description, boolean runsTests, boolean longRunning) {

    private static final int LISTED_MODULES = 10;
    private static final Set<String> MAVEN_BUILDERS = Set.of("singlethreaded", "multithreaded");
    private static final Pattern SELECTED_TESTS = Pattern.compile(" tests=(part of )?(one|list|pattern)/");

    private static final Pattern GOALS = Pattern.compile("^goals=\\[([^\\]]+)\\] ");

    /** The last one, because that is the one a JVM uses. */
    private static final Pattern HEAP_OF_MAVEN =
            Pattern.compile(" maven=\\[(?:[^\\]]* )?-Xmx(\\d{1,15})([kKmMgG]?)[^\\]]*\\] ");

    /** What a JVM needs besides its heap: classes, compiled code, threads and buffers. */
    private static final long BESIDES_THE_HEAP = 512;

    /** The same for two builds of one kind, and safe as the name of a file. */
    String key() {
        return UUID.nameUUIDFromBytes((project + "\n" + description).getBytes(StandardCharsets.UTF_8)).toString();
    }

    boolean runsSelectedTests() {
        return runsSelectedTests(description);
    }

    /**
     * Whether {@code -Dtest} chose the unit tests of a build. Then it needs far less than one that runs all of them.
     *
     * @param description the one of a kind, also when it was stored by an older version
     */
    static boolean runsSelectedTests(String description) {
        return SELECTED_TESTS.matcher(description).find();
    }

    /**
     * The most that a build can use when everything happens in the JVM of Maven and that one has an {@code -Xmx}. Empty
     * for all other builds, because the heap of Maven says nothing about the processes that it starts.
     */
    OptionalLong highest() {
        Matcher goals = GOALS.matcher(description);
        Matcher heap = HEAP_OF_MAVEN.matcher(description);
        if (!goals.find() || !Goals.stayInMaven(List.of(goals.group(1).split(", "))) || !heap.find()) {
            return OptionalLong.empty();
        }
        long size = Long.parseLong(heap.group(1));
        long megabytes = switch (heap.group(2).toLowerCase(Locale.ROOT)) {
            case "g" -> size * 1024;
            case "m" -> size;
            case "k" -> size / 1024;
            default -> size / (1024 * 1024);
        };
        return OptionalLong.of(megabytes + BESIDES_THE_HEAP);
    }

    static BuildKind of(MavenSession session, List<String> goals) {
        return of(session, goals, ManagementFactory.getRuntimeMXBean().getInputArguments());
    }

    /**
     * Uses what Maven made of the command line, not the words on it: the modules that it builds and the profiles that
     * are active. So {@code -pl}, {@code -am}, {@code -rf} and {@code -r} need no rules here, and neither do settings
     * and profiles.
     *
     * @param jvmArguments the ones of the JVM of Maven
     */
    static BuildKind of(MavenSession session, List<String> goals, List<String> jvmArguments) {
        MavenExecutionRequest request = session.getRequest();
        List<MavenProject> projects = session.getProjects();
        String tests = MemoryProperties.tests(
                request.getUserProperties(), projects.stream().map(MavenProject::getProperties).toList());
        String description = "goals=" + goals.stream().map(Goals::withoutVersion).toList()
                + " modules=" + modules(session)
                + " profiles=" + profiles(projects)
                + " threads=" + request.getDegreeOfConcurrency()
                + builder(request.getBuilderId())
                + " tests=" + tests
                + " maven=[" + MemoryProperties.jvmOptions(jvmArguments) + "] "
                + MemoryProperties.describe(request.getUserProperties());
        MavenProject root = root(session);
        return new BuildKind(
                root.getGroupId() + ":" + root.getArtifactId(),
                allProjects(session).size(),
                description,
                !tests.equals(MemoryProperties.NO_TESTS) && Goals.runTests(goals),
                Goals.longRunning(goals));
    }

    /** Another builder can run the tests of more modules at the same time. The ones of Maven follow from the threads. */
    private static String builder(String id) {
        return id == null || MAVEN_BUILDERS.contains(id) ? "" : " builder=" + id;
    }

    /** The project that Maven was started for. With {@code -pl} it may not be part of the build. */
    private static MavenProject root(MavenSession session) {
        return allProjects(session).stream()
                .filter(MavenProject::isExecutionRoot)
                .findFirst()
                .orElseGet(session::getTopLevelProject);
    }

    private static String modules(MavenSession session) {
        TreeSet<String> built = session.getProjects().stream()
                .map(MavenProject::getArtifactId)
                .collect(Collectors.toCollection(TreeSet::new));
        boolean withoutModules = !session.getRequest().isRecursive() && !root(session).getModules().isEmpty();
        if (session.getProjects().size() == allProjects(session).size() && !withoutModules) {
            return "all";
        }
        return built.size() <= LISTED_MODULES ? built.toString() : built.size() + " " + MemoryProperties.hash(built);
    }

    private static List<MavenProject> allProjects(MavenSession session) {
        return Optional.ofNullable(session.getAllProjects()).orElseGet(session::getProjects);
    }

    /** Also the ones that a property, a file, the settings or the JDK activates, and the ones of parents. */
    private static TreeSet<String> profiles(List<MavenProject> projects) {
        return projects.stream()
                .flatMap(project -> project.getInjectedProfileIds().values().stream())
                .flatMap(Collection::stream)
                .collect(Collectors.toCollection(TreeSet::new));
    }
}

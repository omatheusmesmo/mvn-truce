package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Reads what the kernel reports, from {@code /proc} and the version 2 control groups. */
final class LinuxMemory {

    private static final long BYTES_PER_MEGABYTE = 1024L * 1024;
    private static final Pattern USER = Pattern.compile("user-(\\d+)\\.slice");

    private final Path proc;
    private final Path controlGroups;

    LinuxMemory() {
        this(Path.of("/proc"), Path.of("/sys/fs/cgroup"));
    }

    LinuxMemory(Path proc, Path controlGroups) {
        this.proc = proc;
        this.controlGroups = controlGroups;
    }

    /** Empty where the kernel does not report it, for example on macOS and Windows. */
    Optional<MemorySnapshot> snapshot() {
        List<String> lines = lines(proc.resolve("meminfo"));
        long total = statistic(lines, "MemTotal:") / 1024;
        long available = statistic(lines, "MemAvailable:") / 1024;
        if (total <= 0 || available < 0) {
            return Optional.empty();
        }
        return Optional.of(limitedByControlGroups(new MemorySnapshot(total, available)));
    }

    /** Resident memory of a process and everything it started. Pages shared by several processes count for each. */
    long treeUsage(long pid) {
        return treeUsage(Set.of(pid)).get(pid);
    }

    /** The same for several processes. Looking at all processes takes most of the time, and happens only once. */
    Map<Long, Long> treeUsage(Set<Long> pids) {
        Map<Long, List<Long>> children = pids.isEmpty() ? Map.of() : children();
        return pids.stream().collect(Collectors.toMap(Function.identity(), pid -> usage(tree(pid, children))));
    }

    /** Whether a control group already limits this process. */
    boolean limited() {
        for (Path group = ownControlGroup(); inside(group); group = group.getParent()) {
            if (number(group.resolve("memory.max")) > 0) {
                return true;
            }
        }
        return false;
    }

    /** Empty when the process is gone or the system has no version 2 control groups. */
    Optional<Path> controlGroup(long pid) {
        return controlGroupOf(Long.toString(pid));
    }

    /**
     * Megabytes that a group of the user may take, as it is in force now. Empty when the group does not exist, for
     * example because no build has used it since the computer started.
     */
    OptionalLong limitOfUserGroup(String name) {
        for (Path group = ownControlGroup(); inside(group); group = group.getParent()) {
            Matcher user = USER.matcher(group.getFileName().toString());
            if (user.matches()) {
                Path manager = group.resolve("user@" + user.group(1) + ".service");
                long limit = number(manager.resolve("app.slice").resolve(name).resolve("memory.max"));
                return limit > 0 ? OptionalLong.of(limit / BYTES_PER_MEGABYTE) : OptionalLong.empty();
            }
        }
        return OptionalLong.empty();
    }

    /** How many processes of the control group the kernel ended for lack of memory, whoever had none left. */
    long killed(Path group) {
        return Math.max(0, statistic(lines(group.resolve("memory.events")), "oom_kill"));
    }

    /** How many processes the kernel ended for lack of memory since the computer started, in all groups and outside. */
    long killed() {
        return Math.max(0, statistic(lines(proc.resolve("vmstat")), "oom_kill"));
    }

    /** How often this control group itself, and not one above or below it, had no memory left. */
    long outOfMemory(Path group) {
        return Math.max(0, statistic(lines(group.resolve("memory.events.local")), "oom"));
    }

    private boolean inside(Path group) {
        return group != null && group.startsWith(controlGroups);
    }

    private long usage(Set<Long> pids) {
        return pids.stream()
                .mapToLong(pid -> Math.max(0, statistic(lines(proc.resolve(pid + "/status")), "VmRSS:")) / 1024)
                .sum();
    }

    private Map<Long, List<Long>> children() {
        Map<Long, List<Long>> children = new HashMap<>();
        try (DirectoryStream<Path> processes = Files.newDirectoryStream(proc, "[0-9]*")) {
            for (Path process : processes) {
                long pid = Long.parseLong(process.getFileName().toString());
                ProcessTable.parent(process)
                        .ifPresent(parent -> children.computeIfAbsent(parent, key -> new ArrayList<>()).add(pid));
            }
        } catch (IOException | DirectoryIteratorException e) {
            return children;
        }
        return children;
    }

    /** Processes come and go while they are read, so an id that is used again must not lead in a circle. */
    private static Set<Long> tree(long root, Map<Long, List<Long>> children) {
        Set<Long> tree = new LinkedHashSet<>();
        Deque<Long> open = new ArrayDeque<>(List.of(root));
        while (!open.isEmpty()) {
            long pid = open.pop();
            if (tree.add(pid)) {
                open.addAll(children.getOrDefault(pid, List.of()));
            }
        }
        return tree;
    }

    private MemorySnapshot limitedByControlGroups(MemorySnapshot host) {
        MemorySnapshot result = host;
        for (Path group = ownControlGroup(); inside(group); group = group.getParent()) {
            long limit = number(group.resolve("memory.max"));
            if (limit > 0) {
                long reclaimable = Math.max(0, statistic(lines(group.resolve("memory.stat")), "inactive_file"));
                long used = Math.max(0, number(group.resolve("memory.current")) - reclaimable);
                result = new MemorySnapshot(
                        Math.min(result.total(), limit / BYTES_PER_MEGABYTE),
                        Math.min(result.available(), Math.max(0, limit - used) / BYTES_PER_MEGABYTE));
            }
        }
        return result;
    }

    private Path ownControlGroup() {
        return controlGroupOf("self").orElse(null);
    }

    private Optional<Path> controlGroupOf(String process) {
        return lines(proc.resolve(process).resolve("cgroup")).stream()
                .filter(line -> line.startsWith("0::/"))
                .map(line -> controlGroups.resolve(line.substring("0::/".length())).normalize())
                .findFirst();
    }

    private static long statistic(List<String> lines, String name) {
        for (String line : lines) {
            String[] fields = line.trim().split("\\s+");
            if (fields.length > 1 && fields[0].equals(name)) {
                return parse(fields[1]);
            }
        }
        return -1;
    }

    private static long number(Path file) {
        List<String> lines = lines(file);
        return lines.isEmpty() ? -1 : parse(lines.get(0).trim());
    }

    private static long parse(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static List<String> lines(Path file) {
        try {
            return Files.readAllLines(file);
        } catch (IOException e) {
            return List.of();
        }
    }
}

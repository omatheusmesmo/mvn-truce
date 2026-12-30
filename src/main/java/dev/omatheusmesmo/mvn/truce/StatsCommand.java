package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/** Sums up the builds of the last days: whether they waited, how they ended and how many ran together. */
final class StatsCommand {

    private static final int DEFAULT_DAYS = 7;
    private static final String ROW = "%-32s %6s %7s %7s %13s %12s %9s";

    private StatsCommand() {
    }

    /** @param project empty for all of them */
    record Request(int days, Optional<String> project, boolean json) {

        /** Empty when the arguments make no sense. */
        static Optional<Request> parse(List<String> arguments) {
            int days = DEFAULT_DAYS;
            Optional<String> project = Optional.empty();
            boolean json = false;
            for (int next = 0; next < arguments.size(); next++) {
                boolean hasValue = next + 1 < arguments.size();
                if (arguments.get(next).equals("--json")) {
                    json = true;
                } else if (arguments.get(next).equals("--project") && hasValue) {
                    project = Optional.of(arguments.get(++next));
                } else if (arguments.get(next).equals("--days") && hasValue
                        && arguments.get(next + 1).matches("[1-9]\\d?")
                        && Integer.parseInt(arguments.get(next + 1)) <= BuildLog.DAYS_KEPT) {
                    days = Integer.parseInt(arguments.get(++next));
                } else {
                    return Optional.empty();
                }
            }
            return Optional.of(new Request(days, project, json));
        }
    }

    static void print(Path home, Request request, Instant now, PrintStream out) throws IOException {
        List<BuildLog.Entry> entries = new BuildLog(home)
                .since(now.minus(Duration.ofDays(request.days()))).stream()
                        .filter(entry -> request.project().map(entry.project()::equals).orElse(true))
                        .toList();
        List<BuildLog.Entry> builds = entries.stream().filter(entry -> !entry.longRunning()).toList();
        int developmentModes = entries.size() - builds.size();
        out.println(request.json()
                ? json(request.days(), builds, developmentModes)
                : text(request.days(), builds, developmentModes));
    }

    private static String text(int days, List<BuildLog.Entry> builds, int developmentModes) {
        List<String> lines = new ArrayList<>();
        lines.add("last " + days + (days == 1 ? " day: " : " days: ") + builds.size()
                + (builds.size() == 1 ? " build" : " builds")
                + (developmentModes > 0 ? ", and " + developmentModes + (developmentModes == 1 ? " development mode" : " development modes") : ""));
        if (!builds.isEmpty()) {
            Summary all = Summary.of(builds);
            Together together = Together.of(builds);
            lines.add("ended: " + counts(builds, entry -> entry.end().word().replace('_', ' ')));
            lines.add("started: "
                    + counts(builds, entry -> entry.agent().isEmpty() ? "by hand" : "by " + entry.agent()));
            lines.add("waited: " + all.waited()
                    + (all.waited() == 0
                            ? ""
                            : " (" + counts(waiting(builds), StatsCommand::reason) + "), at most " + Messages.format(all.longestWait())
                                    + ", " + Messages.format(all.allWaits()) + " in total"));
            lines.add("waited although there was room for what they used: " + all.inVain()
                    + (all.inVain() == 0 ? "" : ", " + Messages.format(all.waitsInVain()) + " in total"));
            lines.add("started without room: " + all.withoutRoom());
            lines.add("used more than they asked for: " + all.aboveEstimate());
            lines.add("together: at most " + together.most() + " at once, more than one during "
                    + Messages.format(together.several()) + " of " + Messages.format(together.any()));
            lines.add("");
            lines.add(ROW.formatted(
                    "project", "builds", "failed", "waited", "longest wait", "median time", "peak"));
            byProject(builds).forEach((project, own) -> lines.add(row(project, Summary.of(own))));
        }
        return String.join(System.lineSeparator(), lines);
    }

    private static String row(String project, Summary summary) {
        return ROW.formatted(
                project,
                summary.builds(),
                summary.notSucceeded(),
                summary.waited(),
                summary.waited() == 0 ? "-" : Messages.format(summary.longestWait()),
                summary.median().map(Messages::format).orElse("-"),
                summary.peak() == 0 ? "-" : Megabytes.format(summary.peak()));
    }

    private static String json(int days, List<BuildLog.Entry> builds, int developmentModes) {
        Together together = Together.of(builds);
        return "{\"days\":" + days + ",\"development_modes\":" + developmentModes + ","
                + fields(builds)
                + ",\"most_at_once\":" + together.most()
                + ",\"busy_s\":" + together.any().toSeconds()
                + ",\"several_at_once_s\":" + together.several().toSeconds()
                + byProject(builds).entrySet().stream()
                        .map(project -> "{\"project\":" + StatusCommand.quoted(project.getKey()) + ","
                                + fields(project.getValue()) + "}")
                        .collect(Collectors.joining(",", ",\"projects\":[", "]}"));
    }

    private static String fields(List<BuildLog.Entry> builds) {
        Summary summary = Summary.of(builds);
        return "\"builds\":" + summary.builds()
                + ",\"ended\":" + object(builds, entry -> entry.end().word())
                + ",\"started_by\":" + object(builds, StatsCommand::starter)
                + ",\"waited\":" + summary.waited()
                + ",\"waited_for\":" + object(waiting(builds), StatsCommand::reason)
                + ",\"longest_wait_s\":" + summary.longestWait().toSeconds()
                + ",\"all_waits_s\":" + summary.allWaits().toSeconds()
                + ",\"waited_in_vain\":" + summary.inVain()
                + ",\"waits_in_vain_s\":" + summary.waitsInVain().toSeconds()
                + ",\"started_without_room\":" + summary.withoutRoom()
                + ",\"above_estimate\":" + summary.aboveEstimate()
                + ",\"median_s\":" + summary.median().map(Duration::toSeconds).map(String::valueOf).orElse("null")
                + ",\"peak_mb\":" + summary.peak();
    }

    /** The project with the most builds comes first. */
    private static Map<String, List<BuildLog.Entry>> byProject(List<BuildLog.Entry> builds) {
        Map<String, List<BuildLog.Entry>> projects =
                builds.stream().collect(Collectors.groupingBy(BuildLog.Entry::project, TreeMap::new, Collectors.toList()));
        return projects.entrySet().stream()
                .sorted(Comparator.comparingInt(project -> -project.getValue().size()))
                .collect(Collectors.toMap(
                        Map.Entry::getKey, Map.Entry::getValue, (one, other) -> one, LinkedHashMap::new));
    }

    private static List<BuildLog.Entry> waiting(List<BuildLog.Entry> builds) {
        return builds.stream().filter(BuildLog.Entry::hadToWait).toList();
    }

    private static String starter(BuildLog.Entry entry) {
        return entry.agent().isEmpty() ? "person" : entry.agent();
    }

    private static String reason(BuildLog.Entry entry) {
        return entry.waitedFor().isEmpty() ? "unknown" : entry.waitedFor();
    }

    private static String counts(List<BuildLog.Entry> builds, Function<BuildLog.Entry, String> group) {
        return count(builds, group).entrySet().stream()
                .map(entry -> entry.getValue() + " " + entry.getKey())
                .collect(Collectors.joining(", "));
    }

    private static String object(List<BuildLog.Entry> builds, Function<BuildLog.Entry, String> group) {
        return count(builds, group).entrySet().stream()
                .map(entry -> StatusCommand.quoted(entry.getKey()) + ":" + entry.getValue())
                .collect(Collectors.joining(",", "{", "}"));
    }

    private static Map<String, Long> count(List<BuildLog.Entry> builds, Function<BuildLog.Entry, String> group) {
        return builds.stream().collect(Collectors.groupingBy(group, TreeMap::new, Collectors.counting()));
    }

    /** @param median of the builds whose end was seen */
    private record Summary(
            int builds,
            long notSucceeded,
            long waited,
            Duration longestWait,
            Duration allWaits,
            long inVain,
            Duration waitsInVain,
            long withoutRoom,
            long aboveEstimate,
            Optional<Duration> median,
            long peak) {

        static Summary of(List<BuildLog.Entry> builds) {
            List<Duration> times =
                    builds.stream().map(BuildLog.Entry::took).flatMap(Optional::stream).sorted().toList();
            return new Summary(
                    builds.size(),
                    number(builds, entry -> entry.end() != BuildLog.End.SUCCEEDED),
                    number(builds, BuildLog.Entry::hadToWait),
                    builds.stream().map(BuildLog.Entry::waited).max(Comparator.naturalOrder()).orElse(Duration.ZERO),
                    waits(builds, BuildLog.Entry::hadToWait),
                    number(builds, BuildLog.Entry::waitedInVain),
                    waits(builds, BuildLog.Entry::waitedInVain),
                    number(builds, BuildLog.Entry::withoutRoom),
                    number(builds, entry -> entry.peak() > entry.asked()),
                    times.isEmpty() ? Optional.empty() : Optional.of(times.get(times.size() / 2)),
                    builds.stream().mapToLong(BuildLog.Entry::peak).max().orElse(0));
        }

        private static long number(List<BuildLog.Entry> builds, Predicate<BuildLog.Entry> condition) {
            return builds.stream().filter(condition).count();
        }

        private static Duration waits(List<BuildLog.Entry> builds, Predicate<BuildLog.Entry> condition) {
            return builds.stream()
                    .filter(condition)
                    .map(BuildLog.Entry::waited)
                    .reduce(Duration.ZERO, Duration::plus);
        }
    }

    /**
     * Counts only builds whose end was seen.
     *
     * @param most    how many ran at the same time
     * @param any     how long at least one ran
     * @param several how long more than one ran
     */
    private record Together(int most, Duration any, Duration several) {

        static Together of(List<BuildLog.Entry> builds) {
            Map<Instant, Integer> changes = new TreeMap<>();
            for (BuildLog.Entry build : builds) {
                build.took().filter(time -> !time.isZero()).ifPresent(time -> {
                    changes.merge(build.started(), 1, Integer::sum);
                    changes.merge(build.started().plus(time), -1, Integer::sum);
                });
            }
            int running = 0;
            int most = 0;
            Duration any = Duration.ZERO;
            Duration several = Duration.ZERO;
            Instant before = Instant.EPOCH;
            for (Map.Entry<Instant, Integer> change : changes.entrySet()) {
                Duration period = Duration.between(before, change.getKey());
                any = running > 0 ? any.plus(period) : any;
                several = running > 1 ? several.plus(period) : several;
                running += change.getValue();
                most = Math.max(most, running);
                before = change.getKey();
            }
            return new Together(most, any, several);
        }
    }
}

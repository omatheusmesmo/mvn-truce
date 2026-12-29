package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/** What {@code java -jar mvn-truce.jar} does: it shows the queue or the last days, runs a command, or forgets. */
public final class Main {

    static final int WRONG_USAGE = 2;
    private static final String FORGET = "forget";
    private static final String PROJECT = "--project";
    private static final List<String> HELP = List.of("--help", "-h");

    private Main() {
    }

    public static void main(String[] arguments) throws IOException, InterruptedException {
        System.exit(run(List.of(arguments)));
    }

    /** Returns the exit code. */
    static int run(List<String> arguments) throws IOException, InterruptedException {
        boolean run = !arguments.isEmpty() && arguments.get(0).equals("run");
        boolean forget = !arguments.isEmpty() && arguments.get(0).equals(FORGET);
        boolean stats = !arguments.isEmpty() && arguments.get(0).equals("stats");
        List<String> rest = run || forget || stats ? arguments.subList(1, arguments.size()) : arguments;
        if (!rest.isEmpty() && HELP.contains(rest.get(0))) {
            System.out.print(Messages.USAGE);
            return 0;
        }
        if (stats) {
            Optional<StatsCommand.Request> request = StatsCommand.Request.parse(rest);
            if (request.isPresent()) {
                StatsCommand.print(TruceHome.directory(), request.get(), Instant.now(), System.out);
                return 0;
            }
        }
        if (run && rest.size() > 1 && rest.get(0).equals("--")) {
            return RunCommand.run(rest.subList(1, rest.size()));
        }
        if (forget && rest.isEmpty()) {
            return forget(project -> true);
        }
        if (forget && rest.size() == 2 && rest.get(0).equals(PROJECT)) {
            return forget(project -> matches(rest.get(1), project));
        }
        if (run || forget || stats || !rest.isEmpty() && !rest.equals(List.of("--json"))) {
            System.err.print(Messages.USAGE);
            return WRONG_USAGE;
        }
        StatusCommand.print(!rest.isEmpty(), System.out);
        return 0;
    }

    private static int forget(Predicate<String> project) throws IOException {
        int forgotten = new PeakHistory(TruceHome.directory(), 0).forget(project);
        System.out.println("Forgot the memory of " + forgotten + (forgotten == 1 ? " kind" : " kinds") + " of builds.");
        return 0;
    }

    /**
     * A project is {@code groupId:artifactId}, and its last part is enough. A command has the name of its program in
     * that place.
     */
    static boolean matches(String wanted, String project) {
        return project.equals(wanted) || project.endsWith(":" + wanted);
    }
}

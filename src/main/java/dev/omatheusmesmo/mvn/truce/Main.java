package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.util.List;

/** What {@code java -jar mvn-truce.jar} does: it shows the queue, or runs a command through it. */
public final class Main {

    static final int WRONG_USAGE = 2;
    private static final List<String> HELP = List.of("--help", "-h");

    private Main() {
    }

    public static void main(String[] arguments) throws IOException, InterruptedException {
        System.exit(run(List.of(arguments)));
    }

    /** Returns the exit code. */
    static int run(List<String> arguments) throws IOException, InterruptedException {
        boolean run = !arguments.isEmpty() && arguments.get(0).equals("run");
        List<String> rest = run ? arguments.subList(1, arguments.size()) : arguments;
        if (!rest.isEmpty() && HELP.contains(rest.get(0))) {
            System.out.print(Messages.USAGE);
            return 0;
        }
        if (run && rest.size() > 1 && rest.get(0).equals("--")) {
            return RunCommand.run(rest.subList(1, rest.size()));
        }
        if (run || !rest.isEmpty() && !rest.equals(List.of("--json"))) {
            System.err.print(Messages.USAGE);
            return WRONG_USAGE;
        }
        StatusCommand.print(!rest.isEmpty(), System.out);
        return 0;
    }
}

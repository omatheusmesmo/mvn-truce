package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.util.List;

/** What {@code java -jar mvn-truce.jar} does: {@code run -- <command>} runs a command, and anything else shows the queue. */
public final class Main {

    private Main() {
    }

    public static void main(String[] arguments) throws IOException, InterruptedException {
        List<String> words = List.of(arguments);
        if (!words.isEmpty() && words.get(0).equals("run")) {
            System.exit(RunCommand.main(words.subList(1, words.size())));
        }
        StatusCommand.main(arguments);
    }
}

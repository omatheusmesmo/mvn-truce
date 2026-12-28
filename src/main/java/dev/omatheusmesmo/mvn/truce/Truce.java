package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;

/** What a Maven build and any other command have in common: the settings, the queue and the shared memory limit. */
final class Truce {

    private static final String PROJECT_CONFIGURATION = ".mvn/truce.properties";
    private static final Duration PAUSE = Duration.ofSeconds(1);

    private final TruceConfig config;
    private final LinuxMemory memory;
    private final MemorySnapshot before;
    private final TicketStore store;
    private final String agent;
    private final Messages messages;
    private final Output output;
    private volatile Ticket waiting;

    private Truce(
            TruceConfig config,
            LinuxMemory memory,
            MemorySnapshot before,
            TicketStore store,
            Optional<String> agent,
            Output output) {
        this.config = config;
        this.memory = memory;
        this.before = before;
        this.store = store;
        this.agent = agent.orElse("");
        this.messages = new Messages(agent.isPresent(), config);
        this.output = output;
    }

    /** Empty when it is off, not possible on this system, or when a build that already has the memory started this one. */
    static Optional<Truce> open(Properties commandLine, Path root, Output output) throws IOException {
        Map<String, String> environment = System.getenv();
        TruceConfigLoader.Settings settings = TruceConfigLoader.load(
                commandLine, environment, root.resolve(PROJECT_CONFIGURATION), TruceHome.userConfiguration());
        TruceConfig config = settings.config();
        LinuxMemory memory = new LinuxMemory();
        Optional<MemorySnapshot> before = memory.snapshot();
        TicketStore store = new TicketStore(TruceHome.directory());
        if (disabled(config, environment)
                || before.isEmpty()
                || !store.enclosing(ProcessHandle.current()).isEmpty()) {
            return Optional.empty();
        }
        settings.warnings().forEach(warning -> output.warn(Messages.PREFIX + warning));
        return Optional.of(
                new Truce(config, memory, before.get(), store, AgentDetector.detect(environment), output));
    }

    /** For a build that ends, or goes on without the queue, before it was let in. */
    void leave() throws IOException {
        Ticket mine = waiting;
        if (mine != null) {
            store.remove(mine);
        }
    }

    /** Returns when the build may start. The build in the queue is this process, with everything it starts. */
    AdmittedBuild enter(Work work) throws IOException, InterruptedException, NotStartedException {
        long pid = ProcessHandle.current().pid();
        PeakHistory history = new PeakHistory(TruceHome.directory());
        Ticket ticket = new Ticket(
                pid,
                ProcessTable.start(pid).orElseThrow(),
                Instant.now(),
                Optional.empty(),
                config.estimateOf(history.estimate(work.kind()).orElse(config.defaultEstimate())),
                work.name(),
                agent,
                work.workplace(),
                work.outputs(),
                work.longRunning());
        waiting = ticket;
        AdmissionPolicy policy =
                new AdmissionPolicy(config.reserveOf(before.total()), other -> memory.treeUsage(other.pid()));
        Gate gate = new Gate(store, policy, () -> memory.snapshot().orElse(before), config, PAUSE);
        Gate.Passage passage = gate.enter(ticket, waiting -> output.warn(messages.waiting(waiting)));

        if (passage.result() == Gate.Result.REFUSED) {
            throw new NotStartedException(messages.timedOut(passage));
        }
        if (passage.result() == Gate.Result.FORCED) {
            output.warn(messages.timedOut(passage));
        } else if (passage.decision().outcome() == Decision.Outcome.START_TOO_LARGE) {
            output.warn(messages.tooLarge(ticket));
        } else if (passage.announced()) {
            output.warn(messages.started(passage));
        }
        if (ProcessTable.sandboxed() && config.report() != ReportMode.OFF) {
            output.warn(messages.sandboxed());
        }
        MemoryRecorder recorder = new MemoryRecorder(
                () -> memory.treeUsage(pid),
                () -> memory.snapshot().map(MemorySnapshot::available).orElse(Long.MAX_VALUE));
        return new AdmittedBuild(
                passage.ticket(), work.kind(), passage.waited(), store, history, recorder, messages, config.report(), output);
    }

    /** Empty when it is off or when there can be none. */
    Optional<MemoryLimit> limit() throws InterruptedException {
        long shared = config.sharedLimitOf(before.total());
        if (config.limit() && shared < MemoryLimit.SMALLEST) {
            output.warn(Messages.PREFIX + "The reserve in " + TruceHome.userConfiguration() + " leaves less than "
                    + Megabytes.format(MemoryLimit.SMALLEST) + " for all builds, so there is no memory limit.");
            return Optional.empty();
        }
        MemoryLimit limit = new MemoryLimit(memory, config.group(), shared, config.limitSize());
        return config.limit() && limit.prepare() ? Optional.of(limit) : Optional.empty();
    }

    private static boolean disabled(TruceConfig config, Map<String, String> environment) {
        return config.mode() == TruceMode.OFF || config.mode() == TruceMode.AUTO && environment.containsKey("CI");
    }

    /**
     * What is about to start.
     *
     * @param outputs     the directories that no other build may write to at the same time
     * @param longRunning whether it is a development mode, which stays open for hours
     */
    record Work(BuildKind kind, String name, Workplace workplace, Set<String> outputs, boolean longRunning) {
    }

    interface Output {

        void warn(String message);

        void info(String message);
    }

    /** The build has to give up, because it waited long enough and must not start without room. */
    static final class NotStartedException extends Exception {

        private static final long serialVersionUID = 1L;

        NotStartedException(String message) {
            super(message);
        }
    }
}

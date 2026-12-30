package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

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
    private final List<String> warnings;
    private final boolean inside;

    private Truce(
            TruceConfig config,
            LinuxMemory memory,
            MemorySnapshot before,
            TicketStore store,
            Optional<String> agent,
            Output output,
            List<String> warnings,
            boolean inside) {
        this.config = config;
        this.memory = memory;
        this.before = before;
        this.store = store;
        this.agent = agent.orElse("");
        this.messages = new Messages(agent.isPresent(), config);
        this.output = output;
        this.warnings = warnings;
        this.inside = inside;
    }

    /**
     * Empty when it is off, not possible on this system, or when another build started this one and already has its
     * directories too. A build that holds directories never contains one that waits, so it always ends, and no two
     * builds can wait for each other.
     */
    static Optional<Truce> open(Properties commandLine, Path root, Output output) throws IOException {
        Map<String, String> environment = System.getenv();
        TruceConfigLoader.Settings settings = TruceConfigLoader.load(
                commandLine, environment, root.resolve(PROJECT_CONFIGURATION), TruceHome.userConfiguration());
        TruceConfig config = settings.config();
        LinuxMemory memory = new LinuxMemory();
        Optional<MemorySnapshot> before = memory.snapshot();
        TicketStore store = new TicketStore(TruceHome.directory());
        if (!config.activeIn(environment) || before.isEmpty()) {
            return Optional.empty();
        }
        List<Ticket> enclosing = store.enclosing(ProcessHandle.current());
        if (enclosing.stream().anyMatch(ticket -> !ticket.outputs().isEmpty())) {
            return Optional.empty();
        }
        return Optional.of(new Truce(
                config,
                memory,
                before.get(),
                store,
                AgentDetector.detect(environment),
                output,
                settings.warnings(),
                !enclosing.isEmpty()));
    }

    /** Whether a build that already has the memory started this one, which then waits only for its directories. */
    boolean inside() {
        return inside;
    }

    /** Returns when the build may start. The build in the queue is this process, with everything it starts. */
    AdmittedBuild enter(Work work) throws IOException, InterruptedException, NotStartedException {
        long pid = ProcessHandle.current().pid();
        long reserve = config.reserveOf(before.total());
        PeakHistory history = new PeakHistory(TruceHome.directory(), (before.total() - reserve) / 2);
        BuildLog log = new BuildLog(TruceHome.directory());
        long estimate = inside ? 0 : history.estimate(work.kind()).orElse(config.defaultEstimate());
        if (!inside) {
            warnings.forEach(warning -> output.warn(Messages.PREFIX + warning));
            history.begin(work.kind(), Instant.now());
        }
        Ticket ticket = new Ticket(
                pid,
                ProcessTable.start(pid).orElseThrow(),
                work.kind().key(),
                Instant.now(),
                Duration.ZERO,
                Optional.empty(),
                Optional.empty(),
                estimate,
                work.name(),
                agent,
                work.workplace(),
                work.outputs(),
                work.kind().longRunning(),
                inside,
                Ticket.Seen.NOTHING);
        Gate gate = new Gate(
                store,
                new AdmissionPolicy(reserve),
                () -> memory.snapshot().orElse(before),
                memory::treeUsage,
                config,
                PAUSE);
        AtomicReference<Decision> held = new AtomicReference<>();
        Gate.Passage passage;
        try (IdleMemory idle = new IdleMemory()) {
            passage = gate.enter(ticket, new Gate.Observer() {

                @Override
                public void waits(Gate.Waiting waiting) {
                    held.compareAndSet(null, waiting.decision());
                    output.queue(messages.waiting(waiting));
                    idle.release();
                }

                @Override
                public void returned(Duration waitedBefore) {
                    output.queue(messages.returned(waitedBefore));
                }

                @Override
                public void found(Ticket ended) {
                    log.add(BuildLog.Entry.found(ended), Instant.now());
                    try {
                        history.learnFrom(ended, memory.killed());
                    } catch (IOException e) {
                        return;
                    }
                }
            });
        }

        Admission admission = new Admission(
                passage.waited(),
                Optional.ofNullable(held.get()).map(Decision::reason).orElse(""),
                Optional.ofNullable(held.get()).map(Decision::free),
                passage.result() == Gate.Result.FORCED
                        || passage.decision().outcome() == Decision.Outcome.START_TOO_LARGE);
        if (passage.result() == Gate.Result.REFUSED) {
            log.add(
                    BuildLog.Entry.of(passage.ticket(), admission, 0, Optional.empty(), BuildLog.End.NOT_STARTED),
                    Instant.now());
            throw new NotStartedException(messages.timedOut(passage));
        }
        if (passage.result() == Gate.Result.UNDECIDED) {
            output.queue(messages.withoutQueue(passage));
        } else if (passage.result() == Gate.Result.FORCED) {
            output.queue(messages.timedOut(passage));
        } else if (passage.decision().outcome() == Decision.Outcome.START_TOO_LARGE) {
            output.queue(messages.tooLarge(ticket));
        } else if (passage.announced()) {
            output.queue(messages.started(passage));
        }
        if (!inside && ProcessTable.sandboxed() && config.report() != ReportMode.OFF) {
            output.warn(messages.sandboxed());
        }
        MemoryRecorder recorder = new MemoryRecorder(
                () -> memory.treeUsage(pid),
                () -> memory.snapshot().map(MemorySnapshot::available).orElse(Long.MAX_VALUE));
        return new AdmittedBuild(
                passage.ticket(),
                work.kind(),
                admission,
                store,
                history,
                log,
                recorder,
                messages,
                config.report(),
                output,
                memory.killed());
    }

    /** Empty when there can be none. */
    Optional<MemoryLimit> limit() throws InterruptedException {
        long shared = config.sharedLimitOf(before.total());
        if (shared < MemoryLimit.SMALLEST) {
            output.warn(Messages.PREFIX + "The reserve in " + TruceHome.userConfiguration() + " leaves less than "
                    + Megabytes.format(MemoryLimit.SMALLEST) + " for all builds, so there is no memory limit.");
            return Optional.empty();
        }
        MemoryLimit limit = new MemoryLimit(memory, config.group(), shared);
        return limit.prepare() ? Optional.of(limit) : Optional.empty();
    }

    /**
     * What is about to start.
     *
     * @param outputs the directories that no other build may write to at the same time
     */
    record Work(BuildKind kind, String name, Workplace workplace, Set<String> outputs) {
    }

    interface Output {

        /** What happens to the build in the queue. Somebody has to see it at once, also when the output is filtered. */
        void queue(String message);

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

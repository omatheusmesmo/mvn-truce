package dev.omatheusmesmo.mvn.truce;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;

import javax.inject.Named;
import javax.inject.Singleton;

import org.apache.maven.AbstractMavenLifecycleParticipant;
import org.apache.maven.MavenExecutionException;
import org.apache.maven.execution.MavenExecutionRequest;
import org.apache.maven.execution.MavenSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Waits after the projects are known and before any goal runs. A problem in the extension never fails a build: it only
 * turns the extension off for that build.
 */
@Named
@Singleton
public class TruceLifecycleParticipant extends AbstractMavenLifecycleParticipant {

    private static final Logger LOGGER = LoggerFactory.getLogger(TruceLifecycleParticipant.class);
    private static final String PROJECT_CONFIGURATION = ".mvn/truce.properties";
    private static final Duration PAUSE = Duration.ofSeconds(1);
    private static final long SAMPLING_MILLIS = 1000;

    private RunningBuild build;

    @Override
    public void afterProjectsRead(MavenSession session) throws MavenExecutionException {
        build = null;
        Optional<String> refusal = Optional.empty();
        try {
            refusal = enter(session);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            forget();
        } catch (IOException | RuntimeException | LinkageError e) {
            forget();
            LOGGER.debug("mvn-truce disabled after an internal problem", e);
        }
        if (refusal.isPresent()) {
            throw new MavenExecutionException(
                    refusal.get(), session.getRequest().getPom());
        }
    }

    @Override
    public void afterSessionEnd(MavenSession session) {
        RunningBuild finished = build;
        build = null;
        if (finished != null) {
            try {
                finished.end(session);
            } catch (IOException | RuntimeException | LinkageError e) {
                LOGGER.debug("mvn-truce could not finish its report", e);
            }
        }
    }

    /** A build that goes on without the extension must not stay in the queue. */
    private static void forget() {
        try {
            new TicketStore(TruceHome.directory()).remove(ProcessHandle.current().pid());
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("mvn-truce could not remove the ticket of this build", e);
        }
    }

    /** Returns the reason when the build must not start. */
    private Optional<String> enter(MavenSession session) throws IOException, InterruptedException {
        MavenExecutionRequest request = session.getRequest();
        Map<String, String> environment = System.getenv();
        Path root = root(request).toPath();
        TruceConfig config = TruceConfigLoader.load(
                request.getUserProperties(),
                environment,
                root.resolve(PROJECT_CONFIGURATION),
                TruceHome.userConfiguration());
        LinuxMemory memory = new LinuxMemory();
        Optional<MemorySnapshot> before = memory.snapshot();
        if (disabled(config, environment) || before.isEmpty()) {
            LOGGER.debug("mvn-truce is off for this build");
            return Optional.empty();
        }
        ProcessHandle process = ProcessHandle.current();
        TicketStore store = new TicketStore(TruceHome.directory());
        if (store.insideAnotherBuild(process)) {
            LOGGER.debug("mvn-truce: started by another build, which already has the memory");
            return Optional.empty();
        }

        Optional<String> agent = AgentDetector.detect(environment);
        Messages messages = new Messages(agent.isPresent(), config);
        BuildKind kind = BuildKind.of(session.getTopLevelProject(), request);
        PeakHistory history = new PeakHistory(TruceHome.directory());
        Ticket ticket = new Ticket(
                process.pid(),
                Ticket.processStart(process),
                Instant.now(),
                Ticket.State.WAITING,
                history.estimate(kind).orElse(config.defaultEstimate()),
                session.getTopLevelProject().getArtifactId(),
                agent.orElse(""),
                Workplace.of(root),
                BuildKind.writesOutput(request.getGoals()));

        AdmissionPolicy policy = new AdmissionPolicy(
                config.reserveOf(before.get().total()), other -> memory.treeUsage(other.pid()));
        Gate gate = new Gate(store, policy, () -> memory.snapshot().orElse(before.get()), config, PAUSE);
        Gate.Passage passage = gate.enter(ticket, waiting -> tell(messages.waiting(waiting)));

        if (passage.result() == Gate.Result.REFUSED) {
            return Optional.of(messages.timedOut(passage));
        }
        if (passage.result() == Gate.Result.FORCED) {
            tell(messages.timedOut(passage));
        } else if (passage.decision().outcome() == Decision.Outcome.START_TOO_LARGE) {
            tell(messages.tooLarge(ticket));
        }

        OptionalLong limit = config.limit() && !insideDaemon()
                ? new MemoryLimit(memory)
                        .apply(process.pid(), config.limitOf(passage.decision().free(), ticket.estimate()))
                : OptionalLong.empty();
        LOGGER.debug("mvn-truce: memory limit in megabytes {}", limit);

        MemoryRecorder recorder = new MemoryRecorder(
                () -> memory.treeUsage(process.pid()),
                () -> memory.snapshot().map(MemorySnapshot::available).orElse(Long.MAX_VALUE));
        request.setExecutionListener(new StepListener(request.getExecutionListener(), recorder));
        recorder.start(SAMPLING_MILLIS);
        build = new RunningBuild(
                ticket, kind, store, history, recorder, messages, config.report(), passage.waited(), memory, limit);
        return Optional.empty();
    }

    /** The Maven daemon serves many builds, so a limit made for one of them would stay for all. */
    private static boolean insideDaemon() {
        return System.getProperty("mvnd.home") != null;
    }

    private static boolean disabled(TruceConfig config, Map<String, String> environment) {
        return config.mode() == TruceMode.OFF || config.mode() == TruceMode.AUTO && environment.containsKey("CI");
    }

    /** Uses the error stream when {@code --quiet} hides warnings, because a silent wait looks like a stuck build. */
    private static void tell(String message) {
        if (LOGGER.isWarnEnabled()) {
            LOGGER.warn("{}", message);
        } else {
            System.err.println(message);
        }
    }

    private static File root(MavenExecutionRequest request) {
        return Objects.requireNonNullElseGet(
                request.getMultiModuleProjectDirectory(), () -> new File(request.getBaseDirectory()));
    }

    private record RunningBuild(
            Ticket ticket,
            BuildKind kind,
            TicketStore store,
            PeakHistory history,
            MemoryRecorder recorder,
            Messages messages,
            ReportMode report,
            Duration waited,
            LinuxMemory memory,
            OptionalLong limit) {

        void end(MavenSession session) throws IOException {
            recorder.close();
            recorder.sample();
            store.remove(ticket.pid());
            boolean failed = session.getResult().hasExceptions();
            MemoryRecorder.Recording recording = recorder.recording();
            long killed = limit.isPresent() ? memory.killedInOwnGroup() : 0;
            if (killed > 0) {
                history.record(kind, Math.max(recording.peak(), PeakHistory.beyond(limit.getAsLong())), true);
                tell(messages.reachedLimit(limit.getAsLong(), killed));
            } else {
                history.record(kind, recording.peak(), failed);
            }
            if (report == ReportMode.OFF) {
                return;
            }
            if (failed && killed == 0) {
                FailureAdvice.of(session.getResult().getExceptions(), recording.lowestAvailable())
                        .ifPresent(advice -> LOGGER.warn("{}", Messages.PREFIX + advice));
            }
            boolean waitedToStart = waited.compareTo(Duration.ofSeconds(1)) >= 0;
            if (report == ReportMode.ON || waitedToStart || !ticket.agent().isEmpty()) {
                LOGGER.info("{}", messages.finished(recording, waited));
            }
            if (report == ReportMode.ON) {
                messages.steps(recording).forEach(line -> LOGGER.info("{}", line));
            }
        }
    }
}

package dev.omatheusmesmo.mvn.truce;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import javax.inject.Named;
import javax.inject.Singleton;

import org.apache.maven.AbstractMavenLifecycleParticipant;
import org.apache.maven.MavenExecutionException;
import org.apache.maven.execution.MavenExecutionRequest;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.project.MavenProject;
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
            tell(Messages.off(e));
            LOGGER.debug("mvn-truce is off for this build", e);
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
        List<String> goals = goals(session);
        BuildKind kind = BuildKind.of(session.getTopLevelProject(), request, goals);
        PeakHistory history = new PeakHistory(TruceHome.directory());
        Ticket ticket = new Ticket(
                process.pid(),
                ProcessTable.start(process.pid()).orElseThrow(),
                Instant.now(),
                Optional.empty(),
                config.estimateOf(history.estimate(kind).orElse(config.defaultEstimate())),
                session.getTopLevelProject().getArtifactId(),
                agent.orElse(""),
                Workplace.of(root),
                Goals.writeOutput(goals) ? directories(session.getProjects()) : Set.of(),
                Goals.longRunning(goals));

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

        if (ProcessTable.sandboxed() && config.report() != ReportMode.OFF) {
            tell(messages.sandboxed());
        }

        MemoryLimit limit = new MemoryLimit(
                memory, config.group(), config.sharedLimitOf(before.get().total()), config.limitSize());
        Optional<KillWatch> watch = config.limit() && !insideDaemon() && limit.prepare()
                ? limit.join(process.pid())
                : Optional.empty();
        LOGGER.debug("mvn-truce: {} the shared memory limit", watch.isPresent() ? "inside" : "outside");

        MemoryRecorder recorder = new MemoryRecorder(
                () -> memory.treeUsage(process.pid()),
                () -> memory.snapshot().map(MemorySnapshot::available).orElse(Long.MAX_VALUE));
        request.setExecutionListener(new StepListener(request.getExecutionListener(), recorder));
        recorder.start(SAMPLING_MILLIS);
        build = new RunningBuild(
                ticket, kind, store, history, recorder, messages, config.report(), passage.waited(), limit, watch);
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

    private static List<String> goals(MavenSession session) {
        String byDefault = session.getTopLevelProject().getDefaultGoal();
        return session.getGoals().isEmpty() && byDefault != null
                ? List.of(byDefault.trim().split("\\s+"))
                : session.getGoals();
    }

    /** Only the modules of this build, so builds of different modules of one project can run together. */
    private static Set<String> directories(List<MavenProject> projects) {
        return projects.stream()
                .map(project -> Workplace.realPath(project.getBasedir().toPath()).toString())
                .collect(Collectors.toUnmodifiableSet());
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
            MemoryLimit limit,
            Optional<KillWatch> watch) {

        void end(MavenSession session) throws IOException {
            recorder.close();
            recorder.sample();
            store.remove(ticket.pid());
            boolean failed = session.getResult().hasExceptions();
            MemoryRecorder.Recording recording = recorder.recording();
            Optional<KillWatch.Kills> kills = watch.flatMap(KillWatch::kills);
            history.record(kind, recording.peak(), failed || kills.isPresent());
            kills.ifPresent(killed -> tell(messages.killed(killed, limit.megabytes(killed.reason()))));
            if (report == ReportMode.OFF) {
                return;
            }
            if (failed && kills.isEmpty()) {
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

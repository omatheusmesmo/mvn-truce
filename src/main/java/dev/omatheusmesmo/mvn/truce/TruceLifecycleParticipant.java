package dev.omatheusmesmo.mvn.truce;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;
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
    private static final Truce.Output LOG = new Log();

    private AdmittedBuild build;

    @Override
    public void afterProjectsRead(MavenSession session) throws MavenExecutionException {
        build = null;
        try {
            enter(session);
        } catch (Truce.NotStartedException e) {
            throw new MavenExecutionException(e.getMessage(), session.getRequest().getPom());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            leave();
        } catch (IOException | RuntimeException | LinkageError e) {
            leave();
            LOG.warn(Messages.off(e));
            LOGGER.debug("mvn-truce is off for this build", e);
        }
    }

    @Override
    public void afterSessionEnd(MavenSession session) {
        AdmittedBuild finished = build;
        build = null;
        if (finished != null) {
            try {
                finished.end(
                        session.getResult().hasExceptions(),
                        recording -> FailureAdvice.of(
                                session.getResult().getExceptions(), recording.lowestAvailable()));
            } catch (IOException | RuntimeException | LinkageError e) {
                LOGGER.debug("mvn-truce could not finish its report", e);
            }
        }
    }

    private void enter(MavenSession session) throws IOException, InterruptedException, Truce.NotStartedException {
        if (!MavenProcess.endsWithTheBuild(System.getProperties())) {
            LOGGER.debug("mvn-truce is off, because Maven was not started by one of its own launchers");
            return;
        }
        List<String> goals = goals(session);
        if (Goals.light(goals)) {
            LOGGER.debug("mvn-truce does nothing for goals that only show something");
            return;
        }
        MavenExecutionRequest request = session.getRequest();
        File root = root(request);
        Optional<Truce> truce = Truce.open(request.getUserProperties(), root.toPath(), LOG);
        boolean writes = Goals.writeOutput(goals);
        if (truce.isEmpty() || truce.get().inside() && !writes) {
            LOGGER.debug("mvn-truce is off for this build, or another build that started this one has what it needs");
            return;
        }
        AdmittedBuild admitted = truce.get()
                .enter(new Truce.Work(
                        BuildKind.of(session, goals),
                        session.getTopLevelProject().getArtifactId(),
                        Workplace.of(root.toPath()),
                        writes ? directories(session.getProjects()) : Set.of()));
        build = admitted;
        if (truce.get().inside()) {
            return;
        }
        new OutOfMemoryOrder().raise();
        Optional<MemoryLimit> limit = truce.get().limit();
        if (limit.isPresent()) {
            admitted.watch(limit.get().join(ProcessHandle.current().pid()));
        }
        request.setExecutionListener(new StepListener(request.getExecutionListener(), admitted.measure()));
    }

    /** Only after the build was let in, since one that never was has already left the queue. */
    private void leave() {
        AdmittedBuild admitted = build;
        build = null;
        try {
            if (admitted != null) {
                admitted.leave();
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("mvn-truce could not remove the ticket of this build", e);
        }
    }

    private static List<String> goals(MavenSession session) {
        String byDefault = session.getTopLevelProject().getDefaultGoal();
        return session.getGoals().isEmpty() && byDefault != null
                ? List.of(byDefault.trim().split("\\s+"))
                : session.getGoals();
    }

    /**
     * Only the modules of this build, so builds of different modules of one project can run together. Maven makes up a
     * project without a directory where there is no {@code pom.xml}.
     */
    private static Set<String> directories(List<MavenProject> projects) {
        return projects.stream()
                .map(MavenProject::getBasedir)
                .filter(Objects::nonNull)
                .map(File::toPath)
                .map(Workplace::realPath)
                .map(Path::toString)
                .collect(Collectors.toUnmodifiableSet());
    }

    private static File root(MavenExecutionRequest request) {
        return Objects.requireNonNullElseGet(
                request.getMultiModuleProjectDirectory(), () -> new File(request.getBaseDirectory()));
    }

    private static final class Log implements Truce.Output {

        /** Maven 4 replaces {@link System#err} with its own output, which scripts read as the result of a quiet build. */
        private static final PrintStream ERRORS = new PrintStream(new FileOutputStream(FileDescriptor.err), true);

        /** Never in the log, since {@code mvn verify | tail} shows nothing of it before the build is done. */
        @Override
        public void queue(String message) {
            ERRORS.println(message);
        }

        /** Uses the error stream when {@code --quiet} hides warnings, because a silent wait looks like a stuck build. */
        @Override
        public void warn(String message) {
            if (LOGGER.isWarnEnabled()) {
                LOGGER.warn("{}", message);
            } else {
                ERRORS.println(message);
            }
        }

        @Override
        public void info(String message) {
            LOGGER.info("{}", message);
        }
    }
}

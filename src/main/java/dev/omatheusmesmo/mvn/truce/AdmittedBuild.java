package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.time.Duration;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Function;

/** A build that left the queue. It is measured until it ends, and then says what happened. */
final class AdmittedBuild {

    private static final long SAMPLING_MILLIS = 1000;
    private static final Duration LOCK_PATIENCE = Duration.ofSeconds(1);

    private final BuildKind kind;
    private final Duration waited;
    private final TicketStore store;
    private final PeakHistory history;
    private final MemoryRecorder recorder;
    private final Messages messages;
    private final ReportMode report;
    private final Truce.Output output;
    private Ticket ticket;
    private Optional<KillWatch> watch = Optional.empty();

    AdmittedBuild(
            Ticket ticket,
            BuildKind kind,
            Duration waited,
            TicketStore store,
            PeakHistory history,
            MemoryRecorder recorder,
            Messages messages,
            ReportMode report,
            Truce.Output output) {
        this.ticket = ticket;
        this.kind = kind;
        this.waited = waited;
        this.store = store;
        this.history = history;
        this.recorder = recorder;
        this.messages = messages;
        this.report = report;
        this.output = output;
    }

    MemoryRecorder measure() {
        recorder.start(SAMPLING_MILLIS);
        return recorder;
    }

    void watch(Optional<KillWatch> group) {
        watch = group;
    }

    /**
     * Gives the place in the queue to the process that does the work. It keeps the place for as long as it lives, also
     * when this process is killed and cannot give it back. The lock only keeps others from seeing both for a moment.
     */
    void handOver(long pid) throws IOException, InterruptedException {
        OptionalLong start = ProcessTable.start(pid);
        if (start.isEmpty()) {
            return;
        }
        Ticket next = ticket().heldBy(pid, start.getAsLong());
        try {
            store.exclusively(LOCK_PATIENCE, () -> replace(next));
        } catch (TicketStore.LockedException e) {
            replace(next);
        }
    }

    void leave() throws IOException {
        store.remove(ticket());
    }

    private Ticket replace(Ticket next) throws IOException {
        store.save(next);
        leave();
        return hold(next);
    }

    private synchronized Ticket ticket() {
        return ticket;
    }

    private synchronized Ticket hold(Ticket next) {
        ticket = next;
        return next;
    }

    /**
     * A build inside another one says nothing, since the outer one reports for both.
     *
     * @param advice what else is known about a build that failed
     */
    void end(boolean failed, Function<MemoryRecorder.Recording, Optional<String>> advice) throws IOException {
        recorder.close();
        leave();
        if (ticket().inside()) {
            return;
        }
        recorder.sample();
        MemoryRecorder.Recording recording = recorder.recording();
        Optional<KillWatch.Kills> kills = watch.flatMap(KillWatch::kills);
        history.record(kind, recording.peak(), ticket().estimate(), failed || kills.isPresent());
        kills.map(messages::killed).ifPresent(output::warn);
        if (report == ReportMode.OFF) {
            return;
        }
        if (failed && kills.isEmpty()) {
            advice.apply(recording).map(text -> Messages.PREFIX + text).ifPresent(output::warn);
        }
        boolean waitedToStart = waited.compareTo(Duration.ofSeconds(1)) >= 0;
        if (report == ReportMode.ON || waitedToStart || !ticket().agent().isEmpty()) {
            output.info(messages.finished(recording, waited));
        }
        if (report == ReportMode.ON) {
            messages.steps(recording).forEach(output::info);
        }
    }
}

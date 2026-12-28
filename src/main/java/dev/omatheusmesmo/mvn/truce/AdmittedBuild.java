package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Function;

/** A build that left the queue. It is measured until it ends, and then says what happened. */
final class AdmittedBuild {

    private static final long SAMPLING_MILLIS = 1000;

    private final Ticket ticket;
    private final BuildKind kind;
    private final Duration waited;
    private final TicketStore store;
    private final PeakHistory history;
    private final MemoryRecorder recorder;
    private final Messages messages;
    private final ReportMode report;
    private final Truce.Output output;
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

    /** @param advice what else is known about a build that failed */
    void end(boolean failed, Function<MemoryRecorder.Recording, Optional<String>> advice) throws IOException {
        recorder.close();
        recorder.sample();
        store.remove(ticket.pid());
        MemoryRecorder.Recording recording = recorder.recording();
        Optional<KillWatch.Kills> kills = watch.flatMap(KillWatch::kills);
        history.record(kind, recording.peak(), ticket.estimate(), failed || kills.isPresent());
        kills.map(messages::killed).ifPresent(output::warn);
        if (report == ReportMode.OFF) {
            return;
        }
        if (failed && kills.isEmpty()) {
            advice.apply(recording).map(text -> Messages.PREFIX + text).ifPresent(output::warn);
        }
        boolean waitedToStart = waited.compareTo(Duration.ofSeconds(1)) >= 0;
        if (report == ReportMode.ON || waitedToStart || !ticket.agent().isEmpty()) {
            output.info(messages.finished(recording, waited));
        }
        if (report == ReportMode.ON) {
            messages.steps(recording).forEach(output::info);
        }
    }
}

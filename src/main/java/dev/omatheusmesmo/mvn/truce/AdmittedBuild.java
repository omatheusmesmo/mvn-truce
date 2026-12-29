package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Function;

/** A build that left the queue. It is measured until it ends, and then says what happened. */
final class AdmittedBuild {

    private static final long SAMPLING_MILLIS = 1000;
    private static final Duration LOCK_PATIENCE = Duration.ofSeconds(1);
    private static final Duration PEAK_PAUSE = Duration.ofSeconds(5);
    private static final double PEAK_STEP = 1.1;

    private final BuildKind kind;
    private final Admission admission;
    private final TicketStore store;
    private final PeakHistory history;
    private final BuildLog log;
    private final MemoryRecorder recorder;
    private final Messages messages;
    private final ReportMode report;
    private final Truce.Output output;
    private final long kernelKills;
    private Ticket ticket;
    private boolean left;
    private long peakWritten = System.nanoTime();
    private Optional<KillWatch> watch = Optional.empty();

    /** @param kernelKills how many processes the kernel had ended for lack of memory when the build started */
    AdmittedBuild(
            Ticket ticket,
            BuildKind kind,
            Admission admission,
            TicketStore store,
            PeakHistory history,
            BuildLog log,
            MemoryRecorder recorder,
            Messages messages,
            ReportMode report,
            Truce.Output output,
            long kernelKills) {
        this.ticket = ticket;
        this.kind = kind;
        this.admission = admission;
        this.store = store;
        this.history = history;
        this.log = log;
        this.recorder = recorder;
        this.messages = messages;
        this.report = report;
        this.output = output;
        this.kernelKills = kernelKills;
    }

    MemoryRecorder measure() {
        recorder.start(SAMPLING_MILLIS, this::keep);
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
        try {
            store.exclusively(LOCK_PATIENCE, () -> replace(pid, start.getAsLong()));
        } catch (TicketStore.LockedException e) {
            replace(pid, start.getAsLong());
        }
    }

    void leave() throws IOException {
        store.remove(lastTicket());
    }

    /** Ends the build without a report, because somebody stopped it. */
    void stop() throws IOException {
        leave();
        log(recorder.recording().peak(), BuildLog.End.STOPPED);
    }

    private void log(long peak, BuildLog.End end) {
        Instant now = Instant.now();
        log.add(BuildLog.Entry.of(ticket(), admission, peak, Optional.of(now), end), now);
    }

    private synchronized Ticket lastTicket() {
        left = true;
        return ticket;
    }

    private synchronized Ticket replace(long pid, long start) throws IOException {
        Ticket next = ticket.heldBy(pid, start);
        store.save(next);
        store.remove(ticket);
        ticket = next;
        return next;
    }

    /** Not each time, since a peak that is a little too low is good enough for a build that was killed. */
    private synchronized void keep(long peak) {
        long now = System.nanoTime();
        if (left
                || ticket.inside()
                || peak <= ticket.seen().peak() * PEAK_STEP
                || now - peakWritten < PEAK_PAUSE.toNanos()) {
            return;
        }
        peakWritten = now;
        ticket = ticket.with(new Ticket.Seen(peak, kernelKills));
        try {
            store.save(ticket);
        } catch (IOException e) {
            return;
        }
    }

    private synchronized Ticket ticket() {
        return ticket;
    }

    /**
     * A build inside another one says nothing, since the outer one reports for both.
     *
     * @param advice what else is known about a build that failed
     */
    void end(boolean failed, Function<MemoryRecorder.Recording, Optional<FailureAdvice.Advice>> advice)
            throws IOException {
        recorder.close();
        leave();
        if (ticket().inside()) {
            return;
        }
        recorder.sample();
        MemoryRecorder.Recording recording = recorder.recording();
        Optional<KillWatch.Kills> kills = watch.flatMap(KillWatch::kills);
        Optional<FailureAdvice.Advice> reason =
                failed && kills.isEmpty() ? advice.apply(recording) : Optional.empty();
        PeakHistory.Outcome outcome = outcome(failed, kills, reason);
        log(recording.peak(), BuildLog.End.valueOf(outcome.name()));
        history.record(kind, outcome, recording, ticket().estimate());
        kills.map(messages::killed).ifPresent(output::warn);
        if (report == ReportMode.OFF) {
            return;
        }
        reason.map(known -> Messages.PREFIX + known.text()).ifPresent(output::warn);
        if (report == ReportMode.ON || admission.hadToWait() || !ticket().agent().isEmpty()) {
            output.info(messages.finished(recording, admission.waited()));
        }
        if (report == ReportMode.ON) {
            messages.steps(recording).forEach(output::info);
        }
    }

    private static PeakHistory.Outcome outcome(
            boolean failed, Optional<KillWatch.Kills> kills, Optional<FailureAdvice.Advice> reason) {
        if (kills.isPresent() || reason.filter(FailureAdvice.Advice::outOfMemory).isPresent()) {
            return PeakHistory.Outcome.OUT_OF_MEMORY;
        }
        return failed ? PeakHistory.Outcome.FAILED : PeakHistory.Outcome.SUCCEEDED;
    }
}

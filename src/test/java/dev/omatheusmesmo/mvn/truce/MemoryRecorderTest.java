package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

class MemoryRecorderTest {

    @Test
    void remembersThePeakOfTheBuildAndOfEachStep() {
        AtomicLong usage = new AtomicLong(200);
        AtomicLong available = new AtomicLong(9_000);
        try (MemoryRecorder recorder = new MemoryRecorder(usage::get, available::get)) {
            recorder.stepStarted("core compiler:compile");
            recorder.sample();
            recorder.stepFinished("core compiler:compile");
            recorder.stepStarted("core surefire:test");
            usage.set(3_000);
            available.set(6_000);
            recorder.sample();
            recorder.stepFinished("core surefire:test");
            usage.set(3_100);
            available.set(8_000);
            recorder.sample();

            MemoryRecorder.Recording recording = recorder.recording();

            assertEquals(3_100, recording.peak());
            assertEquals("core surefire:test", recording.highestSteps());
            assertEquals(6_000, recording.lowestAvailable());
            assertEquals(
                    List.of(
                            new MemoryRecorder.StepPeak("core surefire:test", 3_000),
                            new MemoryRecorder.StepPeak("core compiler:compile", 200)),
                    recording.steps());
        }
    }
}

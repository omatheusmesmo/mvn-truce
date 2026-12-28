package dev.omatheusmesmo.mvn.truce;

import static dev.omatheusmesmo.mvn.truce.Decision.Outcome.START;
import static dev.omatheusmesmo.mvn.truce.Decision.Outcome.START_TOO_LARGE;
import static dev.omatheusmesmo.mvn.truce.Decision.Outcome.WAIT_FOR_MEMORY;
import static dev.omatheusmesmo.mvn.truce.Decision.Outcome.WAIT_FOR_TURN;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class AdmissionPolicyTest {

    private static final Instant NOW = Instant.parse("2026-12-28T12:00:00Z");
    private static final long TOTAL = 30_000;
    private static final long RESERVE = 3_000;

    @Test
    void buildsThatFitTogetherRunTogether() {
        Ticket running = running(1, 4_000);

        assertEquals(START, decide(waiting(2, 4_000, 0), List.of(running), 12_000, Map.of(1L, 4_000L)));
    }

    @Test
    void memoryThatARunningBuildStillHasToTakeIsNotFree() {
        Ticket justStarted = running(1, 6_000);

        assertEquals(WAIT_FOR_MEMORY, decide(waiting(2, 4_000, 0), List.of(justStarted), 12_000, Map.of(1L, 200L)));
    }

    @Test
    void otherProgramsCanHoldABuildWithNoOtherBuildRunning() {
        assertEquals(WAIT_FOR_MEMORY, decide(waiting(1, 4_000, 0), List.of(), 5_000, Map.of()));
    }

    @Test
    void aBuildThatNeverFitsStartsOnceItIsAlone() {
        Ticket huge = waiting(1, 40_000, 0);

        assertEquals(START_TOO_LARGE, decide(huge, List.of(), 20_000, Map.of()));
        assertEquals(WAIT_FOR_MEMORY, decide(huge, List.of(running(2, 1_000)), 20_000, Map.of(2L, 1_000L)));
    }

    @Test
    void theOldestBuildThatFitsGoesFirst() {
        Ticket older = waiting(1, 5_000, 30);
        Ticket newer = waiting(2, 5_000, 10);

        assertEquals(START, decide(older, List.of(newer), 9_000, Map.of()));
        assertEquals(WAIT_FOR_TURN, decide(newer, List.of(older), 9_000, Map.of()));
    }

    @Test
    void aSmallBuildPassesALargeOneThatDoesNotFitYet() {
        Ticket large = waiting(1, 10_000, 30);

        assertEquals(START, decide(waiting(2, 1_000, 10), List.of(large), 6_000, Map.of()));
    }

    @Test
    void aLargeBuildIsNotPassedForever() {
        long tooLong = AdmissionPolicy.PASSING_LIMIT.toSeconds() + 1;
        Ticket large = waiting(1, 10_000, tooLong);

        assertEquals(WAIT_FOR_TURN, decide(waiting(2, 1_000, 10), List.of(large), 6_000, Map.of()));
    }

    @Test
    void aPersonGoesBeforeAnAgentThatCameFirst() {
        Ticket agent = new Ticket(1, 0, NOW.minusSeconds(60), false, 5_000, "sample", "claude-code");
        Ticket person = waiting(2, 5_000, 5);

        assertEquals(START, decide(person, List.of(agent), 9_000, Map.of()));
        assertEquals(WAIT_FOR_TURN, decide(agent, List.of(person), 9_000, Map.of()));
    }

    private static Decision.Outcome decide(
            Ticket mine, List<Ticket> others, long available, Map<Long, Long> usage) {
        return new AdmissionPolicy(RESERVE, ticket -> usage.getOrDefault(ticket.pid(), 0L))
                .decide(mine, others, new MemorySnapshot(TOTAL, available), NOW)
                .outcome();
    }

    private static Ticket running(long pid, long estimate) {
        return waiting(pid, estimate, 100).admitted();
    }

    private static Ticket waiting(long pid, long estimate, long secondsAgo) {
        return new Ticket(pid, 0, NOW.minus(Duration.ofSeconds(secondsAgo)), false, estimate, "sample", "");
    }
}

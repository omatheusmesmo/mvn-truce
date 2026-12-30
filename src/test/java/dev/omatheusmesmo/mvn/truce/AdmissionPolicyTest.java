package dev.omatheusmesmo.mvn.truce;

import static dev.omatheusmesmo.mvn.truce.Decision.Outcome.START;
import static dev.omatheusmesmo.mvn.truce.Decision.Outcome.START_TOO_LARGE;
import static dev.omatheusmesmo.mvn.truce.Decision.Outcome.WAIT_FOR_DIRECTORY;
import static dev.omatheusmesmo.mvn.truce.Decision.Outcome.WAIT_FOR_MEMORY;
import static dev.omatheusmesmo.mvn.truce.Decision.Outcome.WAIT_FOR_TURN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

class AdmissionPolicyTest {

    private static final Instant NOW = Instant.parse("2026-12-28T12:00:00Z");
    private static final Instant EARLIER = NOW.minusSeconds(90);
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

        assertEquals(
                WAIT_FOR_TURN,
                decide(waiting(2, 1_000, 10), List.of(large, running(3, 500)), 6_000, Map.of(3L, 500L)));
    }

    @Test
    void aLargeBuildDoesNotBlockOthersWhileOtherProgramsHoldTheMemory() {
        long tooLong = AdmissionPolicy.PASSING_LIMIT.toSeconds() + 1;
        Ticket large = waiting(1, 10_000, tooLong);

        assertEquals(START, decide(waiting(2, 1_000, 10), List.of(large), 6_000, Map.of()));
    }

    @Test
    void twoBuildsDoNotWriteToTheSameDirectory() {
        Ticket root = writingTo(1, "/work/shop", "/work/shop/core", "/work/shop/web").started(EARLIER);
        Ticket core = writingTo(1, "/work/shop/core").started(EARLIER);

        assertEquals(WAIT_FOR_DIRECTORY, decide(writingTo(2, "/work/shop/core"), List.of(root), 25_000, Map.of()));
        assertEquals(START, decide(writingTo(2, "/work/shop/web"), List.of(core), 25_000, Map.of()));
        assertEquals(START, decide(writingTo(2), List.of(root), 25_000, Map.of()));
    }

    @Test
    void aDevelopmentModeWaitsForItsDirectoryButDoesNotKeepIt() {
        Ticket build = writingTo(1, "/work/shop");
        Ticket development = longRunning(2, "/work/shop");

        assertEquals(WAIT_FOR_DIRECTORY, decide(development, List.of(build.started(EARLIER)), 25_000, Map.of()));
        assertEquals(START, decide(build, List.of(development.started(EARLIER)), 25_000, Map.of()));
    }

    @Test
    void aDevelopmentModeKeepsMemoryOnlyWhileItStarts() {
        Ticket development = longRunning(1);
        Ticket mine = waiting(2, 4_000, 0);

        assertEquals(
                WAIT_FOR_MEMORY, decide(mine, List.of(development.started(NOW.minusSeconds(30))), 7_500, Map.of()));
        assertEquals(START, decide(mine, List.of(development.started(EARLIER)), 7_500, Map.of()));
    }

    @Test
    void aBuildDoesNotWaitForADevelopmentModeToEnd() {
        Ticket development = longRunning(3).started(EARLIER);
        Ticket large = waiting(1, 10_000, AdmissionPolicy.PASSING_LIMIT.toSeconds() + 1);

        assertEquals(START_TOO_LARGE, decide(waiting(1, 40_000, 0), List.of(development), 20_000, Map.of()));
        assertEquals(START, decide(waiting(2, 1_000, 10), List.of(large, development), 6_000, Map.of()));
    }

    @Test
    void buildsWithoutRoomStartAMinuteApart() {
        Ticket first = waiting(1, 5_000, 30);
        Ticket second = waiting(2, 5_000, 10);

        assertTrue(mayForce(first, List.of(second)));
        assertFalse(mayForce(second, List.of(first)));
        assertFalse(mayForce(second, List.of(first.started(NOW.minusSeconds(59)))));
        assertTrue(mayForce(second, List.of(first.started(NOW.minusSeconds(60)))));
        assertTrue(mayForce(second, List.of(first.started(NOW.plusSeconds(600)))));
    }

    @Test
    void aBuildWithoutRoomLeavesEnoughForTheComputer() {
        List<Ticket> running = List.of(running(1, 5_322), running(2, 5_383));
        Map<Long, Long> usage = Map.of(1L, 3_584L, 2L, 2_662L);

        assertFalse(mayForce(waiting(3, 3_154, 600), running, new MemorySnapshot(31_445, 8_806), 6_144, usage));
        assertFalse(mayForce(waiting(3, 3_154, 600), running, new MemorySnapshot(31_445, 11_542), 6_144, usage));
        assertTrue(mayForce(waiting(3, 3_154, 600), running, new MemorySnapshot(31_445, 11_543), 6_144, usage));
    }

    @Test
    void aBuildWithoutRoomNeedNotLeaveMoreThanTheReserve() {
        List<Ticket> running = List.of(running(1, 1_000));

        assertTrue(mayForce(waiting(2, 4_000, 600), running, new MemorySnapshot(TOTAL, 4_000), 0, Map.of(1L, 1_000L)));
        assertFalse(mayForce(waiting(2, 4_000, 600), running, new MemorySnapshot(TOTAL, 3_999), 0, Map.of(1L, 1_000L)));
    }

    @Test
    void aBuildWithoutRoomDoesNotWaitWhenNoMemoryWillComeBack() {
        Ticket development = longRunning(1).started(EARLIER);

        assertTrue(mayForce(waiting(2, 5_000, 600), List.of(development), new MemorySnapshot(TOTAL, 100), RESERVE, Map.of()));
        assertTrue(mayForce(waiting(2, 5_000, 600), List.of(), new MemorySnapshot(TOTAL, 100), RESERVE, Map.of()));
    }

    @Test
    void aBuildNeedNotWaitLongForOtherPrograms() {
        List<Ticket> development = List.of(longRunning(1).started(EARLIER));

        assertTrue(waitsOnlyForOtherPrograms(List.of(), 8_750));
        assertTrue(waitsOnlyForOtherPrograms(development, 8_750));
        assertTrue(waitsOnlyForOtherPrograms(List.of(waiting(3, 5_000, 600)), 8_750));
        assertFalse(waitsOnlyForOtherPrograms(List.of(), 8_749));
        assertFalse(waitsOnlyForOtherPrograms(List.of(running(1, 0)), 8_750));
    }

    @Test
    void anAgentThatCameFirstIsNotForcedToWaitForEveryPerson() {
        Ticket agent = ticket(1, 5_000, 60, "claude-code");
        Ticket person = waiting(2, 5_000, 5);

        assertTrue(mayForce(agent, List.of(person)));
        assertFalse(mayForce(person, List.of(agent)));
    }

    @Test
    void aBuildThatWaitsForADirectoryHoldsNobodyBack() {
        Ticket running = writingTo(1, "/work/shop").started(EARLIER);
        Ticket blocked = ticket(2, 5_000, 300, "", Set.of("/work/shop"), false);
        Ticket mine = waiting(3, 5_000, 10);

        assertEquals(START, decide(mine, List.of(running, blocked), 9_000, Map.of(1L, 1_000L)));
        assertTrue(mayForce(mine, List.of(running, blocked)));
    }

    @Test
    void aPersonGoesBeforeAnAgentThatCameFirst() {
        Ticket agent = ticket(1, 5_000, 60, "claude-code");
        Ticket person = waiting(2, 5_000, 5);

        assertEquals(START, decide(person, List.of(agent), 9_000, Map.of()));
        assertEquals(WAIT_FOR_TURN, decide(agent, List.of(person), 9_000, Map.of()));
    }

    @Test
    void aBuildInsideAnotherWaitsOnlyForItsDirectory() {
        Ticket holder = writingTo(1, "/work/shop").started(EARLIER);

        assertEquals(WAIT_FOR_DIRECTORY, decide(inside(2, "/work/shop"), List.of(holder), 25_000, Map.of()));
        assertEquals(START, decide(inside(2, "/work/web"), List.of(holder), 0, Map.of()));
        assertEquals(START, decide(inside(2, "/work/shop"), List.of(waiting(3, 5_000, 600)), 0, Map.of()));
    }

    @Test
    void aBuildInsideAnotherHoldsItsDirectoryAndNoMemory() {
        Ticket inside = inside(1, "/work/shop").started(NOW);

        assertEquals(WAIT_FOR_DIRECTORY, decide(writingTo(2, "/work/shop"), List.of(inside), 25_000, Map.of()));
        assertEquals(START_TOO_LARGE, decide(waiting(2, 40_000, 0), List.of(inside), 20_000, Map.of()));
        assertTrue(mayForce(waiting(2, 5_000, 30), List.of(inside)));
    }

    private static Ticket inside(long pid, String output) {
        return new Ticket(
                pid,
                0,
                "kind",
                NOW,
                Duration.ZERO,
                Optional.empty(),
                Optional.empty(),
                0,
                "sample",
                "",
                new Workplace("/work", ""),
                Set.of(output),
                false,
                true,
                Ticket.Seen.NOTHING);
    }

    private static boolean mayForce(Ticket mine, List<Ticket> others) {
        return mayForce(mine, others, new MemorySnapshot(TOTAL, TOTAL), RESERVE, Map.of());
    }

    private static boolean mayForce(
            Ticket mine, List<Ticket> others, MemorySnapshot memory, long reserve, Map<Long, Long> usage) {
        Decision decision = new AdmissionPolicy(reserve).decide(mine, others, memory, usage, NOW);
        return AdmissionPolicy.mayForce(mine, others, decision, memory, NOW);
    }

    private static boolean waitsOnlyForOtherPrograms(List<Ticket> others, long available) {
        Ticket mine = waiting(2, 5_000, 120);
        MemorySnapshot memory = new MemorySnapshot(TOTAL, available);
        Decision decision = new AdmissionPolicy(5_000).decide(mine, others, memory, Map.of(), NOW);
        return AdmissionPolicy.waitsOnlyForOtherPrograms(mine, others, decision, memory);
    }

    private static Decision.Outcome decide(
            Ticket mine, List<Ticket> others, long available, Map<Long, Long> usage) {
        return new AdmissionPolicy(RESERVE)
                .decide(mine, others, new MemorySnapshot(TOTAL, available), usage, NOW)
                .outcome();
    }

    private static Ticket running(long pid, long estimate) {
        return waiting(pid, estimate, 100).started(EARLIER);
    }

    private static Ticket waiting(long pid, long estimate, long secondsAgo) {
        return ticket(pid, estimate, secondsAgo, "");
    }

    private static Ticket ticket(long pid, long estimate, long secondsAgo, String agent) {
        return ticket(pid, estimate, secondsAgo, agent, Set.of("/work/" + pid), false);
    }

    private static Ticket writingTo(long pid, String... outputs) {
        return ticket(pid, 1_000, 10, "", Set.of(outputs), false);
    }

    private static Ticket longRunning(long pid, String... outputs) {
        return ticket(pid, 1_000, 10, "", Set.of(outputs), true);
    }

    private static Ticket ticket(
            long pid, long estimate, long secondsAgo, String agent, Set<String> outputs, boolean longRunning) {
        return new Ticket(
                pid,
                0,
                "kind",
                NOW.minus(Duration.ofSeconds(secondsAgo)),
                Duration.ZERO,
                Optional.empty(),
                Optional.empty(),
                estimate,
                "sample",
                agent,
                new Workplace("/work", ""),
                outputs,
                longRunning,
                false,
                Ticket.Seen.NOTHING);
    }
}

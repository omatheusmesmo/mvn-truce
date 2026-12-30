package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

class MessagesTest {

    @Test
    void doesNotBlameOtherProgramsWhenTheReserveIsTheReason() {
        String text = waiting(500, 3_100);

        assertTrue(text.contains("it needs 2.0 GB and 500 MB is free besides the 3.0 GB kept in reserve."), text);
        assertTrue(text.contains(" reserve_mb=3100 "), text);
        assertFalse(text.contains("other programs"), text);
    }

    @Test
    void namesOtherProgramsWhenTheyUseTheMemory() {
        assertTrue(waiting(500, 100).contains(" kept in reserve, other programs use the rest."), waiting(500, 100));
        assertTrue(waiting(500, 0).contains("500 MB is free, other programs use the rest."), waiting(500, 0));
    }

    @Test
    void saysWhenABuildMayUseTheReserve() {
        String text = waiting(500, 3_100);

        assertTrue(text.contains("after 2 min if no other build runs, or else after 10 min."), text);
    }

    @Test
    void namesTheProcessThatHoldsTheDirectory() {
        Ticket holder = ticket().started(Instant.now().minusSeconds(250));

        String text = messages(new Gate.Waiting(
                ticket(),
                new Decision(Decision.Outcome.WAIT_FOR_DIRECTORY, 500, 0),
                List.of(holder),
                Duration.ZERO,
                true,
                Optional.empty()));

        assertTrue(text.contains("the same directory, running now: shop with pid 1 for 4 min 10 s."), text);
        assertTrue(text.contains("reason=directory holder_pid=1 "), text);
    }

    /** The first message says it once, and people do not need it. */
    @Test
    void tellsAnAgentThatAStoppedBuildKeepsItsPlace() {
        String place = "the same command keeps this place and the time waited for 5 min.";

        assertTrue(waiting(500, 3_100).contains(place), waiting(500, 3_100));
        assertFalse(new Messages(false, TruceConfig.defaults()).waiting(forMemory(true)).contains(place));
        assertFalse(messages(forMemory(false)).contains(place));
    }

    private static Gate.Waiting forMemory(boolean first) {
        return new Gate.Waiting(
                ticket(),
                new Decision(Decision.Outcome.WAIT_FOR_MEMORY, 500, 3_100),
                List.of(),
                Duration.ZERO,
                first,
                Optional.empty());
    }

    private static String waiting(long free, long reserve) {
        return messages(new Gate.Waiting(
                ticket(),
                new Decision(Decision.Outcome.WAIT_FOR_MEMORY, free, reserve),
                List.of(),
                Duration.ZERO,
                true,
                Optional.empty()));
    }

    private static String messages(Gate.Waiting waiting) {
        return new Messages(true, TruceConfig.defaults()).waiting(waiting);
    }

    private static Ticket ticket() {
        return new Ticket(
                1,
                0,
                "kind",
                Instant.EPOCH,
                Duration.ZERO,
                Optional.empty(),
                Optional.empty(),
                2_048,
                "shop",
                "",
                new Workplace("/work/shop", ""),
                Set.of(),
                false,
                false,
                Ticket.Seen.NOTHING);
    }
}

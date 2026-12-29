package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

class FailureAdviceTest {

    @Test
    void aFullHeapIsNotTheMemoryOfTheComputer() {
        String advice = advice(new IllegalStateException("tests", new OutOfMemoryError("Java heap space")));

        assertTrue(advice.contains("its own limit (Java heap space)"), advice);
        assertTrue(advice.contains("not the memory of the computer"), advice);
    }

    @Test
    void aKilledForkIsNotATestFailure() {
        String advice = advice(new IllegalStateException(
                "The forked VM terminated without properly saying goodbye. Process Exit Code: 137"));

        assertTrue(advice.contains("not a test failure"), advice);
        assertTrue(advice.contains("300 MB"), advice);
    }

    @Test
    void onlyALackOfFreeMemoryIsAReasonToAskForMore() {
        assertFalse(outOfMemory("OutOfMemoryError: Java heap space, then Process Exit Code: 137"));
        assertTrue(outOfMemory("The command was killed, exit code 137"));
        assertTrue(outOfMemory("Cannot run program \"java\": error=12, Cannot allocate memory"));
        assertTrue(outOfMemory("There is insufficient memory for the Java Runtime Environment to continue."));
    }

    private static boolean outOfMemory(String message) {
        return FailureAdvice.of(List.of(new Exception(message)), 300).orElseThrow().outOfMemory();
    }

    @Test
    void saysNothingAboutOtherFailures() {
        Exception loop = new Exception("There are test failures.");
        loop.addSuppressed(new Exception("exit code 1", loop));

        assertEquals(Optional.empty(), FailureAdvice.of(List.of(loop), 300));
    }

    private static String advice(Throwable failure) {
        return FailureAdvice.of(List.of(failure), 300).orElseThrow().text();
    }
}

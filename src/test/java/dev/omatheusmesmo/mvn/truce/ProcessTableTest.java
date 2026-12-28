package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.OptionalLong;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

class ProcessTableTest {

    private static final String REST = " 1 42 42 0 -1 4194304 97 0 0 0 0 0 0 0 20 0 1 0 49992597 7266304 569";

    @Test
    void theNameOfTheProgramCanLookLikeTheOtherFields() {
        assertEquals(OptionalLong.of(49992597), ProcessTable.start("42 (a) R 1 (b) S" + REST));
    }

    @Test
    void aProcessThatNobodyCollectedHasEnded() {
        assertEquals(OptionalLong.empty(), ProcessTable.start("42 (java) Z" + REST));
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void knowsTheRunningProcess() {
        long pid = ProcessHandle.current().pid();

        assertTrue(ProcessTable.start(pid).isPresent());
        assertEquals(ProcessTable.start(pid), ProcessTable.start(pid));
    }
}

package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.OptionalLong;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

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
    void knowsWhoHasALock(@TempDir Path home) {
        Path file = home.resolve("builds/decisions.lock");
        assertEquals(OptionalLong.empty(), ProcessTable.lockHolder(file));

        try (LockHolder lock = new LockHolder(home)) {
            lock.take();

            assertEquals(OptionalLong.of(lock.process().pid()), ProcessTable.lockHolder(file));
            assertEquals("java", ProcessTable.name(lock.process().pid()));
        }
        assertEquals(OptionalLong.empty(), ProcessTable.lockHolder(file));
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void knowsTheRunningProcess() {
        long pid = ProcessHandle.current().pid();

        assertTrue(ProcessTable.start(pid).isPresent());
        assertEquals(ProcessTable.start(pid), ProcessTable.start(pid));
    }
}

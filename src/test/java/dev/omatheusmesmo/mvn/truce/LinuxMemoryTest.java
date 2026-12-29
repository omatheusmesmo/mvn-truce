package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LinuxMemoryTest {

    private static final long MEGABYTE = 1024 * 1024;

    @TempDir
    Path directory;

    private LinuxMemory memory;

    @BeforeEach
    void host() throws IOException {
        memory = new LinuxMemory(directory.resolve("proc"), directory.resolve("cgroup"));
        write("proc/meminfo", "MemTotal:  16384000 kB\nMemFree: 1024 kB\nMemAvailable:  8192000 kB\n");
        write("proc/self/cgroup", "0::/user/build\n");
    }

    @Test
    void readsTheHostWithoutLimits() throws IOException {
        write("cgroup/user/build/memory.max", "max\n");

        assertEquals(Optional.of(new MemorySnapshot(16_000, 8_000)), memory.snapshot());
    }

    @Test
    void aLimitOnAParentGroupCountsAndFileCacheIsFree() throws IOException {
        write("cgroup/user/build/memory.max", "max\n");
        write("cgroup/user/memory.max", String.valueOf(4_000 * MEGABYTE));
        write("cgroup/user/memory.current", String.valueOf(3_000 * MEGABYTE));
        write("cgroup/user/memory.stat", "anon 1\ninactive_file " + 500 * MEGABYTE + "\n");

        assertEquals(Optional.of(new MemorySnapshot(4_000, 1_500)), memory.snapshot());
    }

    @Test
    void readsTheLimitOfAGroupOfTheUserFromAnySession() throws IOException {
        write("proc/self/cgroup", "0::/user.slice/user-1000.slice/session-2.scope\n");
        write(
                "cgroup/user.slice/user-1000.slice/user@1000.service/app.slice/app-mvntruce.slice/memory.max",
                String.valueOf(4_000 * MEGABYTE));

        assertEquals(OptionalLong.of(4_000), memory.limitOfUserGroup("app-mvntruce.slice"));
        assertEquals(OptionalLong.empty(), memory.limitOfUserGroup("app-other.slice"));
    }

    @Test
    void addsUpWhatAProcessStarted() throws IOException {
        process(10, 1, 100);
        process(11, 10, 20);
        process(12, 11, 3);
        process(20, 1, 7);
        write("proc/30/stat", "gone");

        assertEquals(Map.of(10L, 123L, 20L, 7L, 40L, 0L), memory.treeUsage(Set.of(10L, 20L, 40L)));
        assertEquals(23, memory.treeUsage(11));
    }

    private void process(long pid, long parent, long megabytes) throws IOException {
        write("proc/" + pid + "/stat", pid + " (a) b) S " + parent + " 0".repeat(17) + " 5 0 0");
        write("proc/" + pid + "/status", "Name: a\nVmRSS:  " + megabytes * 1024 + " kB\n");
    }

    @Test
    void isUnknownWhenTheKernelDoesNotReportIt() throws IOException {
        Files.delete(directory.resolve("proc/meminfo"));

        assertEquals(Optional.empty(), memory.snapshot());
    }

    private void write(String file, String content) throws IOException {
        Path path = directory.resolve(file);
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }
}

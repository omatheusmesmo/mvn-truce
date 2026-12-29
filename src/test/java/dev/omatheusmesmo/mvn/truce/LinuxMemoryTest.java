package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.OptionalLong;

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

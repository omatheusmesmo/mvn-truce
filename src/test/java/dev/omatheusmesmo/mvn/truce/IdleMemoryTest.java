package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.management.ManagementFactory;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sun.management.HotSpotDiagnosticMXBean;

class IdleMemoryTest {

    @Test
    void theHeapGrowsAsBeforeOnceTheBuildStarts() {
        List<String> before = ratios();

        try (IdleMemory memory = new IdleMemory()) {
            assertEquals(before, ratios(), "a build that does not wait keeps its memory");
            memory.release();
            memory.release();
            assertEquals(List.of("5", "10"), ratios());
        }

        assertEquals(before, ratios());
    }

    private static List<String> ratios() {
        HotSpotDiagnosticMXBean options = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
        return List.of(
                options.getVMOption("MinHeapFreeRatio").getValue(), options.getVMOption("MaxHeapFreeRatio").getValue());
    }
}

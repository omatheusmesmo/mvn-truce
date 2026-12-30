package dev.omatheusmesmo.mvn.truce;

import java.lang.management.ManagementFactory;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.management.JMException;
import javax.management.ObjectName;

import com.sun.management.HotSpotDiagnosticMXBean;

/**
 * Gives memory back while this build only waits. Maven has read the projects by then, and the JVM would keep the space
 * that this needed until the build starts, so several waiting builds could take the room of one that runs.
 *
 * <p>It helps with the G1 collector, which returns free heap when it is told to keep less of it. A JVM that knows
 * nothing of this keeps its memory, and nothing else changes.
 */
final class IdleMemory implements AutoCloseable {

    private static final String LEAST_FREE = "MinHeapFreeRatio";
    private static final String MOST_FREE = "MaxHeapFreeRatio";

    /** The options as they were, in the order in which they can be set back. */
    private final Map<String, String> before = new LinkedHashMap<>();
    private boolean released;

    /**
     * Takes a fraction of a second the first time, and less afterwards. Calling it again is worth it, because the JVM
     * frees more of its own memory while it has nothing to do.
     */
    void release() {
        try {
            if (!released) {
                released = true;
                shrinkHeap();
            }
            ManagementFactory.getPlatformMBeanServer()
                    .invoke(new ObjectName("com.sun.management:type=DiagnosticCommand"), "systemTrimNativeHeap", null, null);
        } catch (JMException | RuntimeException | LinkageError e) {
            return;
        }
    }

    private void shrinkHeap() {
        HotSpotDiagnosticMXBean options = options();
        before.put(MOST_FREE, options.getVMOption(MOST_FREE).getValue());
        before.put(LEAST_FREE, options.getVMOption(LEAST_FREE).getValue());
        options.setVMOption(LEAST_FREE, "5");
        options.setVMOption(MOST_FREE, "10");
        System.gc();
    }

    /** Lets the heap grow as usual again. */
    @Override
    public void close() {
        try {
            for (Map.Entry<String, String> option : before.entrySet()) {
                options().setVMOption(option.getKey(), option.getValue());
            }
        } catch (RuntimeException | LinkageError e) {
            return;
        }
    }

    private static HotSpotDiagnosticMXBean options() {
        return ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
    }
}

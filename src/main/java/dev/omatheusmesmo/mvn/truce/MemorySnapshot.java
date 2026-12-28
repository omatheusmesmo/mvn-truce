package dev.omatheusmesmo.mvn.truce;

/** Memory in megabytes, already limited by the control group this process runs in. */
record MemorySnapshot(long total, long available) {
}

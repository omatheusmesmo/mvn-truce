package dev.omatheusmesmo.mvn.truce;

import java.nio.file.Path;
import java.util.Optional;

/** Tells how many processes of one build the kernel ended, and which limit was the reason. */
final class KillWatch {

    private final LinuxMemory memory;
    private final Path group;
    private final long sharedBefore;
    private Optional<Kills> last = Optional.empty();

    KillWatch(LinuxMemory memory, Path group) {
        this.memory = memory;
        this.group = group;
        this.sharedBefore = memory.outOfMemory(group.getParent());
    }

    /** The group disappears with its last process, so the last count that could be read stays. */
    synchronized Optional<Kills> kills() {
        long count = memory.killed(group);
        if (count > 0) {
            last = Optional.of(new Kills(count, reason()));
        }
        return last;
    }

    /** A kill counts in the group of the process, but the lack of memory only in the group that had none left. */
    private Reason reason() {
        if (memory.outOfMemory(group) > 0) {
            return Reason.OWN_LIMIT;
        }
        return memory.outOfMemory(group.getParent()) > sharedBefore ? Reason.SHARED_LIMIT : Reason.COMPUTER;
    }

    enum Reason {
        OWN_LIMIT,
        SHARED_LIMIT,
        /** No limit was reached, so the whole computer was out of memory. */
        COMPUTER
    }

    record Kills(long count, Reason reason) {
    }
}

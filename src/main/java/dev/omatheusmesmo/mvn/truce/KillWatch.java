package dev.omatheusmesmo.mvn.truce;

import java.nio.file.Path;
import java.util.Optional;

/** Tells how many processes of one build the kernel ended, and whether the shared limit was the reason. */
final class KillWatch {

    private final LinuxMemory memory;
    private final Path group;
    private final long shared;
    private final long sharedBefore;
    private Optional<Kills> last = Optional.empty();

    /** @param shared megabytes for all builds together */
    KillWatch(LinuxMemory memory, Path group, long shared) {
        this.memory = memory;
        this.group = group;
        this.shared = shared;
        this.sharedBefore = memory.outOfMemory(group.getParent());
    }

    /** The group disappears with its last process, so the last count that could be read stays. */
    synchronized Optional<Kills> kills() {
        long count = memory.killed(group);
        if (count > 0) {
            last = Optional.of(new Kills(count, reason(), shared));
        }
        return last;
    }

    /** A kill counts in the group of the process, but the lack of memory only in the group that had none left. */
    private Reason reason() {
        return memory.outOfMemory(group.getParent()) > sharedBefore ? Reason.SHARED_LIMIT : Reason.COMPUTER;
    }

    enum Reason {
        SHARED_LIMIT,
        /** No limit was reached, so the whole computer was out of memory. */
        COMPUTER
    }

    /** @param limit megabytes of the shared limit, also when it was not reached */
    record Kills(long count, Reason reason, long limit) {
    }
}

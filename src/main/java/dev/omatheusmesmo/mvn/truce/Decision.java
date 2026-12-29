package dev.omatheusmesmo.mvn.truce;

/**
 * @param free    memory a new build may use, in megabytes: what is available, less the reserve and less what the running
 *                builds are still expected to take
 * @param reserve memory kept for everything else, in megabytes
 */
record Decision(Outcome outcome, long free, long reserve) {

    enum Outcome {
        START,
        /** Larger than the computer allows even when idle, so waiting cannot help. */
        START_TOO_LARGE,
        WAIT_FOR_MEMORY,
        /** Another build is writing to the same directory. */
        WAIT_FOR_DIRECTORY,
        WAIT_FOR_TURN,
        /** The queue cannot decide, because another process keeps its lock. */
        WAIT_FOR_LOCK
    }

    Decision with(Outcome other) {
        return new Decision(other, free, reserve);
    }

    /** One word for what a waiting build waits for. */
    String reason() {
        return switch (outcome) {
            case WAIT_FOR_DIRECTORY -> "directory";
            case WAIT_FOR_TURN -> "turn";
            case WAIT_FOR_LOCK -> "lock";
            default -> "memory";
        };
    }

    boolean starts() {
        return outcome == Outcome.START || outcome == Outcome.START_TOO_LARGE;
    }
}

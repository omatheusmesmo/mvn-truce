package dev.omatheusmesmo.mvn.truce;

/**
 * @param free memory a new build may use, in megabytes: what is available, less the reserve and less what the running
 *             builds are still expected to take
 */
record Decision(Outcome outcome, long free) {

    enum Outcome {
        START,
        /** Larger than the computer allows even when idle, so waiting cannot help. */
        START_TOO_LARGE,
        WAIT_FOR_MEMORY,
        WAIT_FOR_TURN
    }

    boolean starts() {
        return outcome == Outcome.START || outcome == Outcome.START_TOO_LARGE;
    }
}

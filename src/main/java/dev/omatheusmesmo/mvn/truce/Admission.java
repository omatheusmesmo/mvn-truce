package dev.omatheusmesmo.mvn.truce;

import java.time.Duration;

/**
 * How a build came out of the queue.
 *
 * @param waitedFor   what it waited for at first, in one word, or nothing
 * @param withoutRoom whether it started although its memory was not free
 */
record Admission(Duration waited, String waitedFor, boolean withoutRoom) {

    /** For a build that only its ticket tells about. */
    static Admission unknown(Duration waited) {
        return new Admission(waited, "", false);
    }

    boolean hadToWait() {
        return waited.compareTo(Duration.ofSeconds(1)) >= 0;
    }
}

package dev.omatheusmesmo.mvn.truce;

import java.time.Duration;
import java.util.Optional;

/**
 * How a build came out of the queue.
 *
 * @param waitedFor   what it waited for at first, in one word, or nothing
 * @param free        megabytes that it could have used when it began to wait, below zero when the reserve was in use
 * @param withoutRoom whether it started although its memory was not free
 */
record Admission(Duration waited, String waitedFor, Optional<Long> free, boolean withoutRoom) {

    boolean hadToWait() {
        return waited.compareTo(Duration.ofSeconds(1)) >= 0;
    }
}

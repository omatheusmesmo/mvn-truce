package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.OptionalInt;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OutOfMemoryOrderTest {

    @TempDir
    Path directory;

    private Path file;
    private OutOfMemoryOrder order;

    @BeforeEach
    void create() {
        file = directory.resolve("oom_score_adj");
        order = new OutOfMemoryOrder(file);
    }

    @Test
    void raisesALowerValueAndCanRestoreIt() throws IOException {
        Files.writeString(file, "200\n");

        OptionalInt before = order.raise();
        assertEquals("500", Files.readString(file));

        order.restore(before);
        assertEquals("200", Files.readString(file));
    }

    @Test
    void neverLowersAValue() throws IOException {
        Files.writeString(file, "800\n");

        order.restore(order.raise());

        assertEquals("800\n", Files.readString(file));
    }

    @Test
    void doesNothingWhereTheSystemDoesNotHaveIt() {
        order.restore(order.raise());

        assertFalse(Files.exists(file));
    }
}

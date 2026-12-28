package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkplaceTest {

    @TempDir
    Path temporary;

    private Path directory;

    @BeforeEach
    void resolve() throws IOException {
        directory = temporary.toRealPath();
    }

    @Test
    void readsTheBranchAboveTheBuildDirectory() throws IOException {
        Path module = Files.createDirectories(directory.resolve("shop/service"));
        head(directory.resolve("shop/.git"), "ref: refs/heads/fix/cart\n");

        assertEquals(new Workplace(module.toString(), "fix/cart"), Workplace.of(module));
    }

    @Test
    void readsTheBranchOfAWorktree() throws IOException {
        head(directory.resolve("shop/.git/worktrees/shop-fix"), "ref: refs/heads/fix\n");
        Path worktree = Files.createDirectories(directory.resolve("shop-fix"));
        Files.writeString(
                worktree.resolve(".git"), "gitdir: " + directory.resolve("shop/.git/worktrees/shop-fix") + "\n");

        assertEquals(new Workplace(worktree.toString(), "fix"), Workplace.of(worktree));
    }

    @Test
    void aDetachedHeadHasNoBranch() throws IOException {
        head(directory.resolve(".git"), "0b1f38c26a0d4b0e8f6a4a52d3b1c7e9f0a1b2c3\n");

        assertEquals("", Workplace.of(directory).branch());
    }

    private static void head(Path git, String content) throws IOException {
        Files.writeString(Files.createDirectories(git).resolve("HEAD"), content);
    }
}

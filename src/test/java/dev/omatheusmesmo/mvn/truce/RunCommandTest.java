package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RunCommandTest {

    private static final List<String> COMMAND = List.of("/usr/bin/npx", "playwright", "test", "--token=secret");

    @TempDir
    Path temporary;

    private Path shop;
    private Path worktree;

    @BeforeEach
    void cloneWithAWorktree() throws IOException {
        shop = Files.createDirectories(temporary.toRealPath().resolve("shop"));
        Path data = Files.createDirectories(shop.resolve(".git/worktrees/shop-fix"));
        Files.writeString(shop.resolve(".git/HEAD"), "ref: refs/heads/main\n");
        Files.writeString(data.resolve("HEAD"), "ref: refs/heads/fix\n");
        Files.writeString(data.resolve("commondir"), "../..\n");
        worktree = Files.createDirectories(shop.resolveSibling("shop-fix"));
        Files.writeString(worktree.resolve(".git"), "gitdir: " + data + "\n");
    }

    @Test
    void worktreesShareWhatWasLearnedAndClonesDoNot() throws IOException {
        Path clone = Files.createDirectories(shop.resolveSibling("clone"));
        Files.createDirectories(clone.resolve(".git"));

        assertEquals(kind(COMMAND, shop), kind(COMMAND, worktree));
        assertNotEquals(kind(COMMAND, shop), kind(COMMAND, clone));
    }

    @Test
    void theDirectoryAndTheArgumentsMakeAnotherKind() throws IOException {
        Path module = Files.createDirectories(shop.resolve("web"));

        assertNotEquals(kind(COMMAND, shop), kind(COMMAND, module));
        assertNotEquals(kind(COMMAND, shop), kind(List.of("/usr/bin/npx", "playwright", "test"), shop));
        assertNotEquals(kind(List.of("npm", "a b"), shop), kind(List.of("npm", "a", "b"), shop));
    }

    @Test
    void keepsTheNameOfTheProgramButNotTheArguments() {
        Truce.Work work = RunCommand.work(COMMAND, worktree, RunCommand.root(worktree));

        assertEquals("npx", work.name());
        assertEquals("fix", work.workplace().branch());
        assertFalse(work.toString().contains("secret"), work.toString());
        assertFalse(work.toString().contains("playwright"), work.toString());
    }

    @Test
    void usesTheSettingsOfTheNearestMavenDirectory() throws IOException {
        Path backend = Files.createDirectories(shop.resolve("backend"));
        Files.createDirectories(backend.resolve(".mvn"));

        assertEquals(backend, RunCommand.root(Files.createDirectories(backend.resolve("ui"))));
        assertEquals(shop, RunCommand.root(Files.createDirectories(shop.resolve("web"))));
    }

    @Test
    void findsAProgramTheWayAShellDoes() throws IOException {
        Path tools = Files.createDirectories(shop.resolve("tools"));
        Files.writeString(tools.resolve("lint"), "");
        File here = shop.toFile();

        assertTrue(RunCommand.exists("lint", here, "/nix:" + tools));
        assertTrue(RunCommand.exists("lint", tools.toFile(), "/nix:"), "an empty entry is the current directory");
        assertTrue(RunCommand.exists("tools/lint", here, "/nix"));
        assertTrue(RunCommand.exists(tools.resolve("lint").toString(), here, "/nix"));
        assertTrue(RunCommand.exists("lint", here, null));
        assertFalse(RunCommand.exists("lint", here, "/nix"));
        assertFalse(RunCommand.exists("./lint", here, tools.toString()));
        assertFalse(RunCommand.exists("tools", here, shop.toString()));
        assertFalse(RunCommand.exists("", here, tools.toString()));
    }

    @Test
    void aNameThatTheLocaleCannotExpressIsNoProblem() {
        assertFalse(RunCommand.exists("\uFFFD", shop.toFile(), "/nix"));
        assertEquals("\uFFFD", RunCommand.work(List.of("bin/\uFFFD"), shop, shop).name());
        assertEquals("command", RunCommand.work(List.of(""), shop, shop).name());
    }

    private static BuildKind kind(List<String> command, Path directory) {
        return RunCommand.work(command, directory, RunCommand.root(directory)).kind();
    }
}

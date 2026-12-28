package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Optional;

/**
 * A Git repository, read without Git.
 *
 * @param top  the directory with the files
 * @param data the directory with the state of Git; each worktree has its own
 */
record GitRepository(Path top, Path data) {

    private static final String BRANCH = "ref: refs/heads/";
    private static final String LINK = "gitdir: ";

    /** Looks in the directory and in the ones above it. */
    static Optional<GitRepository> around(Path directory) {
        for (Path parent = directory; parent != null; parent = parent.getParent()) {
            Path git = parent.resolve(".git");
            if (Files.exists(git)) {
                return Optional.of(new GitRepository(parent, data(parent, git)));
            }
        }
        return Optional.empty();
    }

    /** Empty when no branch is checked out. */
    String branch() {
        String head = read(data.resolve("HEAD"));
        return head.startsWith(BRANCH) ? head.substring(BRANCH.length()) : "";
    }

    /** The same for all worktrees of a clone, and different for each clone. */
    Path common() {
        String common = read(data.resolve("commondir"));
        return common.isEmpty() ? data : Workplace.realPath(data.resolve(common));
    }

    /** In a worktree {@code .git} is a file with the place of the real directory. */
    private static Path data(Path top, Path git) {
        String link = Files.isDirectory(git) ? "" : read(git);
        try {
            return link.startsWith(LINK) ? Workplace.realPath(top.resolve(link.substring(LINK.length()))) : git;
        } catch (InvalidPathException e) {
            return git;
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file).trim();
        } catch (IOException e) {
            return "";
        }
    }
}

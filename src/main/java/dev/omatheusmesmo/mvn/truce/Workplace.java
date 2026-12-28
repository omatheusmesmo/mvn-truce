package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** The directory and the Git branch of a build, which tell the worktrees of a project apart. */
record Workplace(String directory, String branch) {

    private static final String BRANCH = "ref: refs/heads/";
    private static final String WORKTREE = "gitdir: ";

    static Workplace of(Path root) {
        Path directory = realPath(root);
        return new Workplace(directory.toString(), branchOf(directory));
    }

    /** The same for all names of a directory, such as the ones with symbolic links. */
    static Path realPath(Path path) {
        try {
            return path.toRealPath();
        } catch (IOException e) {
            return path.toAbsolutePath().normalize();
        }
    }

    String name() {
        Path name = directory.isEmpty() ? null : Path.of(directory).getFileName();
        return name == null ? "" : name.toString();
    }

    private static String branchOf(Path directory) {
        for (Path parent = directory; parent != null; parent = parent.getParent()) {
            Path git = parent.resolve(".git");
            if (Files.exists(git)) {
                try {
                    String head = Files.readString(gitDirectory(parent, git).resolve("HEAD")).trim();
                    return head.startsWith(BRANCH) ? head.substring(BRANCH.length()) : "";
                } catch (IOException | RuntimeException e) {
                    return "";
                }
            }
        }
        return "";
    }

    /** In a worktree {@code .git} is a file with the place of the real directory. */
    private static Path gitDirectory(Path parent, Path git) throws IOException {
        if (Files.isDirectory(git)) {
            return git;
        }
        return parent.resolve(Files.readString(git).trim().substring(WORKTREE.length()));
    }
}

package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.nio.file.Path;

/** The directory and the Git branch of a build, which tell the worktrees of a project apart. */
record Workplace(String directory, String branch) {

    static Workplace of(Path root) {
        Path directory = realPath(root);
        return new Workplace(directory.toString(), GitRepository.around(directory).map(GitRepository::branch).orElse(""));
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
}

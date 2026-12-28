package dev.omatheusmesmo.mvn.truce;

import java.nio.file.Path;

/** Where all builds of a user meet. It does not follow the local repository, which can differ between builds. */
final class TruceHome {

    private TruceHome() {
    }

    static Path directory() {
        return Path.of(System.getProperty("user.home"), ".m2", "mvn-truce");
    }

    static Path userConfiguration() {
        return directory().resolve("truce.properties");
    }
}

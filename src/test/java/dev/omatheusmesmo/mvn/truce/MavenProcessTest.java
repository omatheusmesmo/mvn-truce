package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MavenProcessTest {

    private static final String SCRIPT = "org.codehaus.plexus.classworlds.launcher.Launcher -o verify";

    @TempDir
    Path directory;

    @ParameterizedTest
    @CsvSource({
        SCRIPT + ", true",
        "org.codehaus.classworlds.Launcher -Didea.version=2026.3 verify, true",
        "org.apache.maven.wrapper.MavenWrapperMain verify, true",
        "org.jetbrains.idea.maven.server.RemoteMavenServer36, false",
        "com.intellij.maven.server.m40.RemoteMavenServer40, false",
        "/ext/redhat.java/server/plugins/org.eclipse.equinox.launcher_1.8.0.jar -data /tmp, false"
    })
    void onlyTheLaunchersOfOneBuildCount(String command, boolean expected) throws IOException {
        assertEquals(expected, endsWithTheBuild(command, "org.apache.maven.cli.MavenCli", Map.of()));
    }

    @Test
    void theDaemonAndTheShellUseTheSameLauncher() throws IOException {
        String maven4 = "org.apache.maven.cling.MavenCling";

        assertTrue(endsWithTheBuild(SCRIPT, maven4, Map.of("maven.mainClass", maven4)));
        assertFalse(endsWithTheBuild(
                SCRIPT, maven4, Map.of("maven.mainClass", "org.apache.maven.cling.MavenShellCling")));
        assertFalse(endsWithTheBuild(SCRIPT, "org.mvndaemon.mvnd.daemon.Server", Map.of()));
    }

    private boolean endsWithTheBuild(String command, String program, Map<String, String> more) throws IOException {
        Path configuration = directory.resolve("m2.conf");
        Files.writeString(configuration, "# Maven\n\nmain is " + program + " from plexus.core\n\n[plexus.core]\n");
        Properties system = new Properties();
        system.setProperty("sun.java.command", command);
        system.setProperty("classworlds.conf", configuration.toString());
        system.putAll(more);
        return MavenProcess.endsWithTheBuild(system);
    }

    @Test
    void anUnknownProcessDoesNotCount() {
        assertFalse(MavenProcess.endsWithTheBuild(new Properties()));
    }
}

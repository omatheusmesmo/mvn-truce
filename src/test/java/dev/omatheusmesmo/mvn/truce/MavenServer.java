package dev.omatheusmesmo.mvn.truce;

import org.codehaus.plexus.classworlds.launcher.Launcher;

/** Runs Maven in its own process and stays afterwards, like the server of an IDE or a daemon. */
final class MavenServer {

    private MavenServer() {
    }

    public static void main(String[] arguments) throws Exception {
        System.out.println("served with exit code " + Launcher.mainWithExitCode(arguments));
        Thread.sleep(Long.MAX_VALUE);
    }
}

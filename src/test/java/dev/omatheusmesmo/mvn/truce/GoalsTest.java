package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class GoalsTest {

    @ParameterizedTest
    @CsvSource({
        "clean verify, true, false",
        "compile, true, false",
        "compiler:compile, true, false",
        "surefire:test@unit, true, false",
        "org.apache.maven.plugins:maven-clean-plugin:3.4.0:clean, true, false",
        "quarkus:dev, false, true",
        "io.quarkus.platform:quarkus-maven-plugin:3.33.1:dev, false, true",
        "spring-boot:run@local, false, true",
        "clean quarkus:dev, true, true",
        "antrun:run, false, false",
        "antrun:run@report, false, false",
        "org.openrewrite.maven:rewrite-maven-plugin:6.24.0:run, false, false",
        "invoker:run, false, false",
        "dependency:tree, false, false",
        "quarkus:test, false, true",
        "quarkus:build, true, false",
        "before:package, true, false",
        "compiler:, true, false",
        ":, false, false",
        "validate, false, false"
    })
    void tellsWhichBuildsWriteAndWhichStayOpen(String goals, boolean writes, boolean longRunning) {
        assertEquals(writes, Goals.writeOutput(List.of(goals.split(" "))));
        assertEquals(longRunning, Goals.longRunning(List.of(goals.split(" "))));
    }

    @ParameterizedTest
    @CsvSource({
        "verify, verify",
        "after:verify, after:verify",
        "surefire:test, surefire:test",
        "surefire:test@unit, surefire:test@unit",
        "org.apache.maven.plugins:maven-surefire-plugin:test, surefire:test",
        "org.apache.maven.plugins:maven-surefire-plugin:3.6.1:test, surefire:test",
        "org.apache.maven.plugins:maven-surefire-plugin:3.6.1:test@a:b, surefire:test@a:b"
    })
    void allFormsOfAGoalAreTheSame(String goal, String expected) {
        assertEquals(expected, Goals.withoutVersion(goal));
    }

    @ParameterizedTest
    @CsvSource({
        "checkstyle:check, true",
        "org.apache.maven.plugins:maven-checkstyle-plugin:3.6.0:check@style, true",
        "clean:clean checkstyle:check, true",
        "clean, false",
        "checkstyle:check verify, false",
        "surefire:test, false",
        "spotbugs:check, false"
    })
    void onlyKnownPluginsStayInTheJvmOfMaven(String goals, boolean stay) {
        assertEquals(stay, Goals.stayInMaven(List.of(goals.split(" "))));
    }

    @ParameterizedTest
    @CsvSource({
        "validate, true",
        "help:evaluate, true",
        "validate dependency:tree, true",
        "org.codehaus.mojo:versions-maven-plugin:2.22.0:display-dependency-updates@here, true",
        "org.apache.maven.plugins:maven-help-plugin:effective-pom, true",
        "versions:set, false",
        "dependency:analyze, false",
        "dependency:tree package, false",
        "initialize, false",
        "rewrite:run, false",
        "quarkus:dev, false"
    })
    void onlyKnownGoalsDoNotWaitForMemory(String goals, boolean light) {
        assertEquals(light, Goals.light(List.of(goals.split(" "))));
    }
}

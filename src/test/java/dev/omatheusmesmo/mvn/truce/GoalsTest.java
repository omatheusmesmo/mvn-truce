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
        "dependency:tree, false, false",
        "validate, false, false"
    })
    void tellsWhichBuildsWriteAndWhichStayOpen(String goals, boolean writes, boolean longRunning) {
        assertEquals(writes, Goals.writeOutput(List.of(goals.split(" "))));
        assertEquals(longRunning, Goals.longRunning(List.of(goals.split(" "))));
    }
}

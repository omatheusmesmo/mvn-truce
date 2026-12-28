package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class BuildKindTest {

    @ParameterizedTest
    @CsvSource({
        "clean verify, true",
        "compile, true",
        "quarkus:dev, false",
        "compile quarkus:dev, false",
        "spring-boot:run, false",
        "dependency:tree, false",
        "validate, false"
    })
    void knowsWhichGoalsHoldTheOutputDirectory(String goals, boolean expected) {
        assertEquals(expected, BuildKind.writesOutput(List.of(goals.split(" "))));
    }
}

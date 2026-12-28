package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Properties;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TruceConfigLoaderTest {

    @TempDir
    Path directory;

    @Test
    void usesTheDefaultsWithoutFiles() {
        assertEquals(TruceConfig.defaults(), load(Map.of(), Map.of()));
    }

    @Test
    void theMostSpecificPlaceWins() throws IOException {
        Files.writeString(directory.resolve("user"), "truce.reserve=1G\ntruce.max-wait=PT1M\ntruce.report=off\n");
        Files.writeString(directory.resolve("project"), "truce.reserve=2G\ntruce.max-wait=PT2M\n");

        TruceConfig config = load(Map.of("truce.reserve", "4G"), Map.of("MVN_TRUCE_MAX_WAIT", "PT3M"));

        assertEquals(OptionalLong.of(4096), config.reserve());
        assertEquals(Duration.ofMinutes(3), config.maxWait());
        assertEquals(ReportMode.OFF, config.report());
    }

    @Test
    void anInvalidValueFallsBackToTheNextPlace() throws IOException {
        Files.writeString(directory.resolve("user"), "truce.on-timeout=fail\ntruce.default-estimate=512M\n");

        TruceConfig config =
                load(Map.of("truce.on-timeout", "explode", "truce.default-estimate", "lots"), Map.of());

        assertEquals(TimeoutAction.FAIL, config.onTimeout());
        assertEquals(512, config.defaultEstimate());
    }

    @Test
    void theLimitCanBeAutomaticOffOrASize() {
        TruceConfig automatic = load(Map.of("truce.limit", "auto"), Map.of());
        TruceConfig fixed = load(Map.of("truce.limit", "3G"), Map.of());

        assertEquals(5_000, automatic.limitOf(5_000, 2_000));
        assertEquals(2_000, automatic.limitOf(-300, 2_000));
        assertEquals(3_072, fixed.limitOf(5_000, 2_000));
        assertFalse(load(Map.of("truce.limit", "off"), Map.of()).limit());
    }

    private TruceConfig load(Map<String, String> commandLine, Map<String, String> environment) {
        Properties properties = new Properties();
        properties.putAll(commandLine);
        return TruceConfigLoader.load(
                properties, environment, directory.resolve("project"), directory.resolve("user"));
    }
}

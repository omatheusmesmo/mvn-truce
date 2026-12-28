package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Properties;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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

        assertTrue(automatic.limit());
        assertEquals(OptionalLong.empty(), automatic.limitSize());
        assertTrue(fixed.limit());
        assertEquals(OptionalLong.of(3_072), fixed.limitSize());
        assertFalse(load(Map.of("truce.limit", "off"), Map.of()).limit());
    }

    @Test
    void aBuildDoesNotAskForMoreThanItsOwnLimit() {
        assertEquals(3_072, load(Map.of("truce.limit", "3G"), Map.of()).estimateOf(5_000));
        assertEquals(1_000, load(Map.of("truce.limit", "3G"), Map.of()).estimateOf(1_000));
        assertEquals(5_000, load(Map.of(), Map.of()).estimateOf(5_000));
    }

    @Test
    void oneBuildCannotChangeWhatAllBuildsShare() throws IOException {
        Files.writeString(directory.resolve("user"), "truce.reserve=2G\ntruce.group=mine1\n");
        Files.writeString(directory.resolve("project"), "truce.reserve=20G\ntruce.group=project\n");

        TruceConfig config = load(
                Map.of("truce.reserve", "28G", "truce.group", "line"),
                Map.of("MVN_TRUCE_RESERVE", "24G", "MVN_TRUCE_GROUP", "environment"));

        assertEquals(28 * 1024, config.reserveOf(32_000));
        assertEquals(32_000 - 2_048, config.sharedLimitOf(32_000));
        assertEquals("mine1", config.group());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "a-b", "Upper", "a.slice", "../x", "abcdefghijklmnopqrstuvwxyz01234"})
    void anInvalidGroupNameIsNotUsed(String name) throws IOException {
        Files.writeString(directory.resolve("user"), "truce.group=" + name + "\n");

        assertEquals(TruceConfig.defaults().group(), load(Map.of(), Map.of()).group());
    }

    @Test
    void zeroIsAReserveButNotALimit() {
        assertEquals(OptionalLong.of(0), load(Map.of("truce.reserve", "0"), Map.of()).reserve());
        assertEquals(TruceConfig.defaults(), load(Map.of("truce.limit", "0M"), Map.of()));
    }

    private TruceConfig load(Map<String, String> commandLine, Map<String, String> environment) {
        Properties properties = new Properties();
        properties.putAll(commandLine);
        return TruceConfigLoader.load(
                properties, environment, directory.resolve("project"), directory.resolve("user"));
    }
}

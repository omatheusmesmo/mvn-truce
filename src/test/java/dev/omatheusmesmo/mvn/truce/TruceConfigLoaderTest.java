package dev.omatheusmesmo.mvn.truce;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Properties;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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

    @ParameterizedTest
    @CsvSource({"PT10M, 600", "90s, 90", "10m, 600", "1h, 3600", "2 H, 7200", "0s, 0"})
    void aTimeCanBeWrittenInAShortForm(String value, long seconds) {
        assertEquals(Duration.ofSeconds(seconds), load(Map.of("truce.max-wait", value), Map.of()).maxWait());
    }

    @ParameterizedTest
    @CsvSource({"4G, 4096", "4GB, 4096", "4g, 4096", "800M, 800", "800mb, 800"})
    void aSizeCanHaveAnyCommonUnit(String value, long megabytes) {
        assertEquals(OptionalLong.of(megabytes), load(Map.of("truce.reserve", value), Map.of()).reserve());
    }

    @Test
    void saysWhatIsUsedInsteadOfAWrongValue() throws IOException {
        Files.writeString(directory.resolve("project"), "truce.max-wait=5m\n");

        List<String> warnings = settings(
                        Map.of("truce.limit", "1M"), Map.of("MVN_TRUCE_MAX_WAIT", "soon"))
                .warnings();

        assertEquals(2, warnings.size(), warnings.toString());
        assertEquals(
                "truce.limit=1M on the command line is not valid. It takes auto, off, or a size from 256M up, such as 6G."
                        + " The default is used: auto.",
                warnings.get(0));
        assertEquals(
                "truce.max-wait=soon in the environment is not valid. It takes a time such as 90s, 10m, 1h or PT10M."
                        + " The value in " + directory.resolve("project") + " is used: 5m.",
                warnings.get(1));
    }

    @Test
    void saysWhichNamesHaveNoEffect() throws IOException {
        Files.writeString(directory.resolve("project"), "truce.group=mine\n");
        Files.writeString(directory.resolve("user"), "truce.reserv=4G\nother=1\n");

        List<String> warnings =
                settings(Map.of("truce.waitmax", "4", "style.color", "never"), Map.of()).warnings();

        assertEquals(3, warnings.size(), warnings.toString());
        assertTrue(warnings.get(0).startsWith("truce.waitmax on the command line is not a setting"));
        assertTrue(warnings.get(1).startsWith("truce.reserv in " + directory.resolve("user") + " is not a setting"));
        assertTrue(warnings.get(2).startsWith("truce.group in " + directory.resolve("project") + " has no effect"));
    }

    @Test
    void saysThatAFileIsDamaged() throws IOException {
        Files.writeString(directory.resolve("user"), "truce.reserve=\\u00zz\n");

        assertTrue(settings(Map.of(), Map.of()).warnings().get(0).contains("could not be read"));
    }

    @Test
    void saysNothingAboutAWrongValueThatIsNotNeeded() throws IOException {
        Files.writeString(directory.resolve("user"), "truce.report=maybe\n");

        assertEquals(List.of(), settings(Map.of("truce.report", "on"), Map.of()).warnings());
    }

    @ParameterizedTest
    @CsvSource({"auto, true, false", "auto, 1, false", "auto, false, true", "auto, '', true", "on, true, true", "off, '', false"})
    void isOffInContinuousIntegrationUnlessTheVariableSaysNo(String mode, String variable, boolean active) {
        assertEquals(active, load(Map.of("truce.mode", mode), Map.of()).activeIn(Map.of("CI", variable)));
    }

    private TruceConfig load(Map<String, String> commandLine, Map<String, String> environment) {
        return settings(commandLine, environment).config();
    }

    private TruceConfigLoader.Settings settings(Map<String, String> commandLine, Map<String, String> environment) {
        Properties properties = new Properties();
        properties.putAll(commandLine);
        return TruceConfigLoader.load(
                properties, environment, directory.resolve("project"), directory.resolve("user"));
    }
}

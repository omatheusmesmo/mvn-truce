package dev.omatheusmesmo.mvn.truce;

import java.nio.file.Path;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Properties;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Looks up each setting in the command line, the environment, the project file and the file of the user, in order. What
 * all builds share comes only from the file of the user, so that one build cannot change it for the others.
 */
final class TruceConfigLoader {

    private final Properties commandLine;
    private final Map<String, String> environment;
    private final Properties project;
    private final Properties user;

    private TruceConfigLoader(
            Properties commandLine, Map<String, String> environment, Properties project, Properties user) {
        this.commandLine = commandLine;
        this.environment = environment;
        this.project = project;
        this.user = user;
    }

    static TruceConfig load(
            Properties commandLine, Map<String, String> environment, Path projectFile, Path userFile) {
        return new TruceConfigLoader(
                        commandLine, environment, PropertyFiles.read(projectFile), PropertyFiles.read(userFile))
                .resolve();
    }

    private TruceConfig resolve() {
        TruceConfig defaults = TruceConfig.defaults();
        return new TruceConfig(
                setting("truce.mode", value -> constant(TruceMode.class, value)).orElse(defaults.mode()),
                setting("truce.reserve", TruceConfigLoader::size)
                        .map(OptionalLong::of)
                        .orElse(defaults.reserve()),
                setting("truce.limit", TruceConfigLoader::onOrSize).orElse(defaults.limit()),
                setting("truce.limit", TruceConfigLoader::limitSize)
                        .map(OptionalLong::of)
                        .orElse(defaults.limitSize()),
                shared("truce.reserve", TruceConfigLoader::size)
                        .map(OptionalLong::of)
                        .orElse(defaults.sharedReserve()),
                shared("truce.group", TruceConfigLoader::group).orElse(defaults.group()),
                setting("truce.default-estimate", TruceConfigLoader::size).orElse(defaults.defaultEstimate()),
                setting("truce.max-wait", TruceConfigLoader::duration).orElse(defaults.maxWait()),
                setting("truce.on-timeout", value -> constant(TimeoutAction.class, value))
                        .orElse(defaults.onTimeout()),
                setting("truce.report", value -> constant(ReportMode.class, value)).orElse(defaults.report()));
    }

    private <T> Optional<T> setting(String name, Function<String, Optional<T>> parser) {
        return firstValid(
                parser,
                commandLine.getProperty(name),
                environment.get(variable(name)),
                project.getProperty(name),
                user.getProperty(name));
    }

    private <T> Optional<T> shared(String name, Function<String, Optional<T>> parser) {
        return firstValid(parser, user.getProperty(name));
    }

    private static <T> Optional<T> firstValid(Function<String, Optional<T>> parser, String... values) {
        return Stream.of(values)
                .filter(Objects::nonNull)
                .map(String::trim)
                .map(parser)
                .flatMap(Optional::stream)
                .findFirst();
    }

    private static String variable(String name) {
        return "MVN_" + name.toUpperCase(Locale.ROOT).replace('.', '_').replace('-', '_');
    }

    private static Optional<String> group(String value) {
        return Optional.of(value).filter(name -> name.matches("[a-z0-9]{1,30}"));
    }

    private static Optional<Boolean> onOrSize(String value) {
        if (value.equalsIgnoreCase("off")) {
            return Optional.of(false);
        }
        return value.equalsIgnoreCase("auto") || limitSize(value).isPresent() ? Optional.of(true) : Optional.empty();
    }

    /** No process can live with a limit of nothing. */
    private static Optional<Long> limitSize(String value) {
        return size(value).filter(size -> size > 0);
    }

    private static Optional<Long> size(String value) {
        OptionalLong size = Megabytes.parse(value);
        return size.isPresent() ? Optional.of(size.getAsLong()) : Optional.empty();
    }

    private static Optional<Duration> duration(String value) {
        try {
            return Optional.of(Duration.parse(value)).filter(duration -> !duration.isNegative());
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }

    private static <E extends Enum<E>> Optional<E> constant(Class<E> type, String value) {
        return Stream.of(type.getEnumConstants())
                .filter(constant -> constant.name().equalsIgnoreCase(value))
                .findFirst();
    }
}

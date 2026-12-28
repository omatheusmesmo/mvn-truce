package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

/**
 * Looks up each setting in the command line, the environment, the project file and the file of the user, in order. What
 * all builds share comes only from the file of the user, so that one build cannot change it for the others.
 */
final class TruceConfigLoader {

    private static final String PREFIX = "truce.";
    private static final int LONGEST_SHOWN_VALUE = 60;

    private final Source commandLine;
    private final Source environment;
    private final Source project;
    private final Source user;
    private final Set<String> warnings = new LinkedHashSet<>();

    private TruceConfigLoader(
            Properties commandLine, Map<String, String> environment, Path projectFile, Path userFile) {
        this.commandLine = new Source(
                "on the command line", setting -> commandLine.getProperty(setting.name()), names(commandLine));
        this.environment = new Source("in the environment", setting -> environment.get(setting.variable()), Set.of());
        this.project = file(projectFile);
        this.user = file(userFile);
    }

    static Settings load(
            Properties commandLine, Map<String, String> environment, Path projectFile, Path userFile) {
        return new TruceConfigLoader(commandLine, environment, projectFile, userFile).resolve();
    }

    private Settings resolve() {
        TruceConfig defaults = TruceConfig.defaults();
        Optional<Setting.Limit> limit = find(Setting.LIMIT);
        TruceConfig config = new TruceConfig(
                find(Setting.MODE).orElse(defaults.mode()),
                find(Setting.RESERVE).map(OptionalLong::of).orElse(defaults.reserve()),
                limit.map(Setting.Limit::active).orElse(defaults.limit()),
                limit.map(Setting.Limit::size).orElse(defaults.limitSize()),
                find(Setting.RESERVE, user).map(OptionalLong::of).orElse(defaults.sharedReserve()),
                find(Setting.GROUP, user).orElse(defaults.group()),
                find(Setting.DEFAULT_ESTIMATE).orElse(defaults.defaultEstimate()),
                find(Setting.MAX_WAIT).orElse(defaults.maxWait()),
                find(Setting.ON_TIMEOUT).orElse(defaults.onTimeout()),
                find(Setting.REPORT).orElse(defaults.report()));
        List.of(commandLine, project, user).forEach(this::warnAboutUnknownNames);
        List.of(commandLine, environment, project).forEach(this::warnAboutGroup);
        return new Settings(config, List.copyOf(warnings));
    }

    private <T> Optional<T> find(Setting<T> setting) {
        return find(setting, commandLine, environment, project, user);
    }

    private <T> Optional<T> find(Setting<T> setting, Source... sources) {
        List<String> wrong = new ArrayList<>();
        Optional<T> result = Optional.empty();
        String used = "The default is used: " + setting.byDefault() + ".";
        for (Source source : sources) {
            Optional<String> value = source.value(setting);
            if (value.isPresent()) {
                result = setting.parser().apply(value.get());
                if (result.isPresent()) {
                    used = "The value " + source.place() + " is used: " + shown(value.get()) + ".";
                    break;
                }
                wrong.add(setting.name() + "=" + shown(value.get()) + " " + source.place() + " is not valid. It takes "
                        + setting.accepted() + ". ");
            }
        }
        for (String text : wrong) {
            warnings.add(text + used);
        }
        return result;
    }

    private void warnAboutUnknownNames(Source source) {
        for (String name : source.names()) {
            if (!Setting.exists(name)) {
                warnings.add(shown(name) + " " + source.place() + " is not a setting of mvn-truce and has no effect.");
            }
        }
    }

    private void warnAboutGroup(Source source) {
        if (source.value(Setting.GROUP).isPresent()) {
            warnings.add(Setting.GROUP.name() + " " + source.place() + " has no effect, because all builds share it."
                    + " It is read only from " + TruceHome.userConfiguration() + ".");
        }
    }

    private Source file(Path file) {
        Properties properties = new Properties();
        if (Files.isRegularFile(file)) {
            try {
                properties = PropertyFiles.load(file);
            } catch (IOException | IllegalArgumentException e) {
                warnings.add(file + " could not be read, so its settings have no effect: " + e);
            }
        }
        Properties content = properties;
        return new Source("in " + file, setting -> content.getProperty(setting.name()), names(content));
    }

    private static Set<String> names(Properties properties) {
        Set<String> names = new TreeSet<>(properties.stringPropertyNames());
        names.removeIf(name -> !name.startsWith(PREFIX));
        return names;
    }

    /** Without line breaks and colours, which a wrong value could bring into the output of the build. */
    private static String shown(String value) {
        String text = value.replaceAll("\\p{Cntrl}", "?");
        return text.length() > LONGEST_SHOWN_VALUE ? text.substring(0, LONGEST_SHOWN_VALUE) + "..." : text;
    }

    /** @param warnings what somebody wrote that has no effect */
    record Settings(TruceConfig config, List<String> warnings) {
    }

    private record Source(String place, Function<Setting<?>, String> values, Set<String> names) {

        Optional<String> value(Setting<?> setting) {
            return Optional.ofNullable(values.apply(setting)).map(String::trim);
        }
    }
}

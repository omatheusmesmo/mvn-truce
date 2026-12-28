package dev.omatheusmesmo.mvn.truce;

import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * One setting: how to read its values, and how to describe them to somebody who wrote a wrong one.
 *
 * @param accepted  what a value can be
 * @param byDefault what is used without a value
 */
record Setting<T>(String name, String accepted, String byDefault, Function<String, Optional<T>> parser) {

    private static final Pattern SIMPLE_DURATION = Pattern.compile("(\\d{1,9})\\s*([smh])", Pattern.CASE_INSENSITIVE);
    private static final String SIZES = "a size such as 4G, 4GB or 800M";

    static final Setting<TruceMode> MODE = constant("truce.mode", TruceMode.class, "auto, on or off", "auto");

    static final Setting<Long> RESERVE =
            new Setting<>("truce.reserve", SIZES + ", or 0", "a tenth of the memory, at least 1 GB", Setting::size);

    static final Setting<Limit> LIMIT = new Setting<>(
            "truce.limit",
            "auto, off, or a size from " + MemoryLimit.SMALLEST + "M up, such as 6G",
            "auto",
            Setting::limit);

    static final Setting<String> GROUP = new Setting<>(
            "truce.group",
            "1 to 30 lower case letters and digits",
            "mvntruce",
            value -> Optional.of(value).filter(name -> name.matches("[a-z0-9]{1,30}")));

    static final Setting<Long> DEFAULT_ESTIMATE = new Setting<>(
            "truce.default-estimate", SIZES, "2G", value -> size(value).filter(size -> size > 0));

    static final Setting<Duration> MAX_WAIT = new Setting<>(
            "truce.max-wait", "a time such as 90s, 10m, 1h or PT10M", "10m", Setting::duration);

    static final Setting<TimeoutAction> ON_TIMEOUT =
            constant("truce.on-timeout", TimeoutAction.class, "run or fail", "run");

    static final Setting<ReportMode> REPORT = constant("truce.report", ReportMode.class, "auto, on or off", "auto");

    private static final List<Setting<?>> ALL =
            List.of(MODE, RESERVE, LIMIT, GROUP, DEFAULT_ESTIMATE, MAX_WAIT, ON_TIMEOUT, REPORT);

    static boolean exists(String name) {
        return ALL.stream().anyMatch(setting -> setting.name().equals(name));
    }

    String variable() {
        return "MVN_" + name.toUpperCase(Locale.ROOT).replace('.', '_').replace('-', '_');
    }

    /** @param size megabytes for a limit that only this build has */
    record Limit(boolean active, OptionalLong size) {
    }

    private static Optional<Limit> limit(String value) {
        if (value.equalsIgnoreCase("off")) {
            return Optional.of(new Limit(false, OptionalLong.empty()));
        }
        if (value.equalsIgnoreCase("auto")) {
            return Optional.of(new Limit(true, OptionalLong.empty()));
        }
        return size(value)
                .filter(size -> size >= MemoryLimit.SMALLEST)
                .map(size -> new Limit(true, OptionalLong.of(size)));
    }

    private static Optional<Long> size(String value) {
        OptionalLong size = Megabytes.parse(value);
        return size.isPresent() ? Optional.of(size.getAsLong()) : Optional.empty();
    }

    private static Optional<Duration> duration(String value) {
        Matcher simple = SIMPLE_DURATION.matcher(value);
        if (simple.matches()) {
            Map<String, Duration> units =
                    Map.of("s", Duration.ofSeconds(1), "m", Duration.ofMinutes(1), "h", Duration.ofHours(1));
            return Optional.of(units.get(simple.group(2).toLowerCase(Locale.ROOT))
                    .multipliedBy(Long.parseLong(simple.group(1))));
        }
        try {
            return Optional.of(Duration.parse(value)).filter(duration -> !duration.isNegative());
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }

    private static <E extends Enum<E>> Setting<E> constant(
            String name, Class<E> type, String accepted, String byDefault) {
        return new Setting<>(name, accepted, byDefault, value -> Stream.of(type.getEnumConstants())
                .filter(constant -> constant.name().equalsIgnoreCase(value))
                .findFirst());
    }
}

package dev.omatheusmesmo.mvn.truce;

import java.util.Locale;
import java.util.OptionalLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class Megabytes {

    private static final Pattern SIZE = Pattern.compile("(\\d{1,9})\\s*([MG])B?|0", Pattern.CASE_INSENSITIVE);

    private Megabytes() {
    }

    static OptionalLong parse(String text) {
        Matcher matcher = SIZE.matcher(text.trim());
        if (!matcher.matches()) {
            return OptionalLong.empty();
        }
        if (matcher.group(1) == null) {
            return OptionalLong.of(0);
        }
        long amount = Long.parseLong(matcher.group(1));
        return OptionalLong.of(matcher.group(2).equalsIgnoreCase("G") ? amount * 1024 : amount);
    }

    static String format(long megabytes) {
        return megabytes < 1024
                ? Math.max(0, megabytes) + " MB"
                : String.format(Locale.ROOT, "%.1f GB", megabytes / 1024.0);
    }
}

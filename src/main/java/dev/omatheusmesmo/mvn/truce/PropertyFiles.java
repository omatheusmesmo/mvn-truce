package dev.omatheusmesmo.mvn.truce;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import java.util.stream.Stream;

final class PropertyFiles {

    static final String SUFFIX = ".properties";
    private static final String UNFINISHED = ".tmp";
    private static final Duration LONGEST_WRITE = Duration.ofHours(1);

    private PropertyFiles() {
    }

    /** Empty when there is no such file or it cannot be read. */
    static Properties read(Path file) {
        try {
            return Files.isRegularFile(file) ? load(file) : new Properties();
        } catch (IOException | IllegalArgumentException e) {
            return new Properties();
        }
    }

    /** @throws IllegalArgumentException when the content is damaged */
    static Properties load(Path file) throws IOException {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(file)) {
            properties.load(reader);
        }
        return properties;
    }

    /** Replaces the file in one step, so another build never reads half of it. */
    static void write(Path file, Properties properties) throws IOException {
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), "write", UNFINISHED);
        try {
            try (Writer writer = Files.newBufferedWriter(temporary)) {
                properties.store(writer, null);
            }
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** Deletes what processes left behind that were killed while they wrote a file, or had no space for it. */
    static void deleteUnfinished(Path directory, Instant now) throws IOException {
        for (Path file : list(directory, UNFINISHED)) {
            if (isUnfinished(file, now)) {
                Files.deleteIfExists(file);
            }
        }
    }

    /** Most of these files exist only for a moment, while another build writes. */
    private static boolean isUnfinished(Path file, Instant now) {
        try {
            return age(file, now).abs().compareTo(LONGEST_WRITE) > 0;
        } catch (IOException e) {
            return false;
        }
    }

    /** Negative after the clock was set back. */
    static Duration age(Path file, Instant now) throws IOException {
        return Duration.between(Files.getLastModifiedTime(file).toInstant(), now);
    }

    static List<Path> list(Path directory) throws IOException {
        return list(directory, SUFFIX);
    }

    private static List<Path> list(Path directory, String suffix) throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(directory)) {
            return files.filter(file -> file.toString().endsWith(suffix)).toList();
        }
    }
}

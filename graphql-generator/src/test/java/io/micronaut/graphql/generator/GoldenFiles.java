package io.micronaut.graphql.generator;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Compares generated sources with the files of {@code src/test/resources/golden}. To write them again after an
 * intended change, run the test with {@code UPDATE_GOLDEN_FILES=true} in the environment and review the diff.
 */
public final class GoldenFiles {

    public static final Path DIRECTORY = Path.of("src/test/resources/golden");

    // not the extension of a source file, so that no build tool takes the files for sources of the module
    private static final String SUFFIX = ".txt";

    private GoldenFiles() {
    }

    /**
     * @param name      the directory of the expected files, in {@link #DIRECTORY}
     * @param generated the directory of the generated sources
     */
    public static void assertMatches(String name, Path generated) {
        Path expectedDirectory = DIRECTORY.resolve(name);
        Map<String, String> actual = read(generated, "");
        if (Boolean.parseBoolean(System.getenv("UPDATE_GOLDEN_FILES"))) {
            write(expectedDirectory, actual);
        }
        Map<String, String> expected = read(expectedDirectory, SUFFIX);
        Set<String> differing = new TreeSet<>(expected.keySet());
        differing.addAll(actual.keySet());
        differing.removeIf(file -> Objects.equals(expected.get(file), actual.get(file)));
        assertEquals(join(expected, differing), join(actual, differing), () -> "Files that differ from "
            + expectedDirectory + ": " + differing + "; run with UPDATE_GOLDEN_FILES=true and review the diff");
    }

    private static String join(Map<String, String> contents, Set<String> files) {
        return files.stream()
            .map(file -> "=== " + file + "\n" + contents.getOrDefault(file, "(no file)\n"))
            .collect(Collectors.joining());
    }

    private static Map<String, String> read(Path directory, String suffix) {
        if (!Files.isDirectory(directory)) {
            return Map.of();
        }
        try (Stream<Path> walk = Files.walk(directory)) {
            Map<String, String> contents = new TreeMap<>();
            walk.filter(file -> Files.isRegularFile(file) && file.toString().endsWith(suffix)).forEach(file -> {
                String name = directory.relativize(file).toString().replace('\\', '/');
                contents.put(name.substring(0, name.length() - suffix.length()), Fixtures.read(file));
            });
            return contents;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void write(Path directory, Map<String, String> contents) {
        try {
            for (String stale : read(directory, SUFFIX).keySet()) {
                Files.delete(directory.resolve(stale + SUFFIX));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        contents.forEach((file, content) -> Fixtures.write(directory, file + SUFFIX, content));
    }
}

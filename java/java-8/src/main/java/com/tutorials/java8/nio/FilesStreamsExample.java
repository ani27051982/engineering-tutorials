package com.tutorials.java8.nio;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Stream-returning file APIs (JEP 109, Standard in Java 8): {@code Files.lines},
 * {@code Files.list}, {@code Files.walk}, {@code Files.find}, {@code BufferedReader.lines}, and
 * the new {@link UncheckedIOException}.
 *
 * <p>These read lazily, so a 10 GB log file is processed line by line instead of loaded into
 * memory. Two rules:
 * <ul>
 *   <li><strong>Close them.</strong> {@code Files.lines/list/walk/find} hold an open file handle
 *       or directory stream; always use try-with-resources.</li>
 *   <li><strong>I/O errors while streaming</strong> cannot be checked exceptions (lambdas cannot
 *       throw them), so they surface as {@link UncheckedIOException} wrapping the
 *       {@link IOException}.</li>
 * </ul>
 * Also new: {@code Files.newBufferedReader(path)}, {@code Files.lines(path)} and
 * {@code Files.readAllLines(path)} default to UTF-8 instead of needing a charset argument.
 * {@code Files.walk} order depends on the file system, so this class sorts what it prints.
 *
 * @author Animesh Kumar Dubey
 */
public final class FilesStreamsExample {

    private FilesStreamsExample() {
    }

    /**
     * Creates a small directory tree to explore.
     *
     * @param root an empty directory
     * @throws IOException if writing fails
     */
    public static void createSampleTree(Path root) throws IOException {
        Files.createDirectories(root.resolve("logs/2014"));
        Files.createDirectories(root.resolve("src"));
        Files.write(root.resolve("logs/2014/app.log"),
                Arrays.asList("INFO start", "WARN disk 91%", "ERROR db down", "INFO stop"), StandardCharsets.UTF_8);
        Files.write(root.resolve("logs/server.log"),
                Arrays.asList("INFO up", "ERROR timeout"), StandardCharsets.UTF_8);
        Files.write(root.resolve("src/Main.java"),
                Arrays.asList("class Main {", "}"), StandardCharsets.UTF_8);
    }

    /**
     * Counts lines per log level in one file, reading lazily.
     *
     * @param file a log file
     * @return level to count, sorted
     * @throws IOException if the file cannot be opened
     */
    public static Map<String, Long> levelCounts(Path file) throws IOException {
        try (Stream<String> lines = Files.lines(file)) { // UTF-8 by default
            return lines.map(l -> l.split(" ")[0])
                    .collect(Collectors.groupingBy(level -> level, TreeMap::new, Collectors.counting()));
        }
    }

    /**
     * Lists the direct children of a directory (not recursive).
     *
     * @param dir the directory
     * @return child names, sorted
     * @throws IOException if the directory cannot be read
     */
    public static List<String> children(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).sorted().collect(Collectors.toList());
        }
    }

    /**
     * Walks the whole tree; paths are printed relative to the root with '/' separators so the
     * output is the same on every OS.
     *
     * @param root the root directory
     * @return all regular files, relative and sorted
     * @throws IOException if walking fails
     */
    public static List<String> allFiles(Path root) throws IOException {
        try (Stream<Path> s = Files.walk(root)) {
            return s.filter(Files::isRegularFile)
                    .map(p -> root.relativize(p).toString().replace('\\', '/'))
                    .sorted()
                    .collect(Collectors.toList());
        }
    }

    /**
     * Files.find filters with a BiPredicate that also receives the file attributes (cheaper than
     * calling Files.isRegularFile per path).
     *
     * @param root the root directory
     * @param suffix file name suffix such as ".log"
     * @return matching files, relative and sorted
     * @throws IOException if walking fails
     */
    public static List<String> findBySuffix(Path root, String suffix) throws IOException {
        try (Stream<Path> s = Files.find(root, Integer.MAX_VALUE,
                (path, attrs) -> attrs.isRegularFile() && path.toString().endsWith(suffix))) {
            return s.map(p -> root.relativize(p).toString().replace('\\', '/')).sorted().collect(Collectors.toList());
        }
    }

    /**
     * Grep across all logs: flatMap from files to their lines.
     *
     * @param root the root directory
     * @param needle the text to find
     * @return "file: line" matches, sorted
     * @throws IOException if walking fails
     */
    public static List<String> grep(Path root, String needle) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(p -> p.toString().endsWith(".log"))
                    .flatMap(p -> linesOf(p).filter(l -> l.contains(needle))
                            .map(l -> p.getFileName() + ": " + l))
                    .sorted()
                    .collect(Collectors.toList());
        }
    }

    /**
     * Reads all lines inside a lambda: the checked IOException must become UncheckedIOException.
     * (Reads eagerly so no file handle is left open inside the outer stream.)
     */
    private static Stream<String> linesOf(Path p) {
        try {
            return Files.readAllLines(p).stream();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * BufferedReader.lines works on any Reader, not just files.
     *
     * @param text multi-line text
     * @return the non-empty lines, trimmed
     */
    public static List<String> nonEmptyLines(String text) {
        try (BufferedReader reader = new BufferedReader(new StringReader(text))) {
            return reader.lines().map(String::trim).filter(l -> !l.isEmpty()).collect(Collectors.toList());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Files.lines / list / walk / find (Standard in Java 8) ==");
        Path root = null;
        try {
            root = Files.createTempDirectory("java8-files");
            createSampleTree(root);
            out.println("levels in logs/2014/app.log: " + levelCounts(root.resolve("logs/2014/app.log")));
            out.println("Files.list(root): " + children(root));
            out.println("Files.walk(root) regular files: " + allFiles(root));
            out.println("Files.find(*.log): " + findBySuffix(root, ".log"));
            out.println("grep ERROR: " + grep(root, "ERROR"));
        } catch (IOException e) {
            out.println("I/O error: " + e.getMessage());
        } finally {
            deleteQuietly(root);
        }
        out.println("BufferedReader.lines: " + nonEmptyLines("first\n\n  second  \nthird\n"));
        try {
            Files.lines(java.nio.file.Paths.get("does-not-exist.txt")).close();
        } catch (java.nio.file.NoSuchFileException e) {
            out.println("Files.lines on a missing file -> NoSuchFileException");
        } catch (IOException e) {
            out.println("unexpected: " + e);
        }
    }

    /**
     * Deletes a directory tree, deepest paths first (walk + reverse sort), ignoring errors.
     *
     * @param root the tree to delete, may be null
     */
    public static void deleteQuietly(Path root) {
        if (root == null) {
            return;
        }
        try (Stream<Path> s = Files.walk(root)) {
            s.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // best effort clean-up of a temp directory
                }
            });
        } catch (IOException ignored) {
            // nothing else we can do
        }
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}

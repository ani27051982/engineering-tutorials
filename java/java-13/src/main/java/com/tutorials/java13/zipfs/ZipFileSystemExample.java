package com.tutorials.java13.zipfs;

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * {@code FileSystems.newFileSystem(Path)} and {@code newFileSystem(Path, Map)} (Java 13): open a
 * zip or jar file as a {@link FileSystem} in one call.
 *
 * <p>The JDK's zip file-system provider ("zipfs") lets you treat an archive like a directory:
 * {@code Files.write}, {@code Files.list}, {@code Files.copy}, {@code Files.walk} all work inside
 * it. Before Java 13 you had to build a {@code jar:file:...!/} URI or pass a {@code ClassLoader}
 * ({@code newFileSystem(path, null)}). Java 13 adds two overloads:
 * <ul>
 *   <li>{@code newFileSystem(Path)}: open an existing archive.</li>
 *   <li>{@code newFileSystem(Path, Map<String, ?> env)}: with options; {@code "create" -> "true"}
 *       creates the archive if it does not exist.</li>
 * </ul>
 * Changes are written to the archive when the file system is closed, so always use
 * try-with-resources.
 *
 * <p>Upgrade trap: the new {@code Map} overload makes the old call
 * {@code FileSystems.newFileSystem(path, null)} ambiguous; it no longer compiles. Cast the null:
 * {@code (ClassLoader) null}.
 *
 * <p>Status: Standard (new API in Java 13).
 *
 * @author Animesh Kumar Dubey
 */
public final class ZipFileSystemExample {

    private ZipFileSystemExample() {
    }

    /**
     * Creates {@code zip} (it must not exist yet) with the given text entries.
     *
     * @param entries entry path inside the archive (e.g. "docs/readme.txt") to text
     */
    public static Path create(Path zip, Map<String, String> entries) {
        // "create" = "true": make a new archive instead of failing because it is missing.
        try (FileSystem fs = FileSystems.newFileSystem(zip, Map.of("create", "true"))) {
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                Path inside = fs.getPath(entry.getKey()); // a Path that belongs to the zip file system
                if (inside.getParent() != null) {
                    Files.createDirectories(inside.getParent());
                }
                Files.writeString(inside, entry.getValue(), StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return zip; // closing the FileSystem above wrote everything to disk
    }

    /** Lists every regular file in the archive, sorted, as "/path (n bytes)". */
    public static List<String> list(Path zip) {
        try (FileSystem fs = FileSystems.newFileSystem(zip);
             Stream<Path> walk = Files.walk(fs.getPath("/"))) {
            return walk.filter(Files::isRegularFile)
                    .map(p -> p + " (" + size(p) + " bytes)")
                    .sorted()
                    .collect(Collectors.toList());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Reads one entry as text. */
    public static String read(Path zip, String entry) throws IOException {
        try (FileSystem fs = FileSystems.newFileSystem(zip)) {
            return Files.readString(fs.getPath(entry));
        }
    }

    /** Adds or replaces one entry in an existing archive. */
    public static void put(Path zip, String entry, String text) throws IOException {
        try (FileSystem fs = FileSystems.newFileSystem(zip)) {
            Files.writeString(fs.getPath(entry), text);
        }
    }

    /** Size of a file, with the IOException turned unchecked for use in a lambda. */
    private static long size(Path p) {
        try {
            return Files.size(p);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Prints the walkthrough; only paths inside the archive are printed. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 13] FileSystems.newFileSystem(Path) for zip files");
        Path dir = null;
        try {
            dir = Files.createTempDirectory("java13-zipfs");
            Path zip = create(dir.resolve("site.zip"), Map.of(
                    "index.html", "<h1>Java 13</h1>",
                    "docs/readme.txt", "zip file systems"));
            out.println("created site.zip: " + list(zip));
            put(zip, "docs/readme.txt", "updated in place");
            out.println("after put: " + list(zip));
            out.println("read docs/readme.txt = " + read(zip, "docs/readme.txt"));
            try {
                read(zip, "missing.txt");
            } catch (IOException e) {
                out.println("read missing.txt -> " + e.getClass().getSimpleName());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            deleteRecursively(dir);
        }
    }

    /** Removes a temporary directory tree. */
    private static void deleteRecursively(Path dir) {
        if (dir == null) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}

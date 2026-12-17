package com.tutorials.java12.files;

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

/**
 * {@code Files.mismatch(Path, Path)} (Java 12): where do two files first differ?
 *
 * <p>It returns the position (0-based byte index) of the first byte that differs, or
 * <b>{@code -1L} when the files are identical</b>. If one file is a prefix of the other, the
 * result is the size of the shorter file (the first position that exists in only one of them).
 * Before Java 12 you compared files by reading both completely, or by hashing them.
 *
 * <p>Details worth knowing:
 * <ul>
 *   <li>Two paths that point to the same file return -1 without reading anything.</li>
 *   <li>A missing file throws {@code NoSuchFileException} (an {@code IOException}).</li>
 *   <li>Byte-wise: "same text, different line endings or charsets" is a mismatch.</li>
 * </ul>
 *
 * <p>Status: Standard (new API in Java 12).
 *
 * @author Animesh Kumar Dubey
 */
public final class FilesMismatchExample {

    private FilesMismatchExample() {
    }

    /**
     * Position of the first differing byte, or -1 when identical.
     *
     * @throws IOException if a file cannot be read (for example it does not exist)
     */
    public static long mismatch(Path a, Path b) throws IOException {
        return Files.mismatch(a, b);
    }

    /** Human-readable comparison result, as a diff tool would print it. */
    public static String compare(Path a, Path b) throws IOException {
        long position = Files.mismatch(a, b);
        if (position == -1L) {
            return a.getFileName() + " and " + b.getFileName() + " are identical";
        }
        return a.getFileName() + " and " + b.getFileName() + " differ at byte " + position;
    }

    /** Prints the walkthrough; only file names (never absolute paths) are printed. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 12] Files.mismatch");
        Path dir = null;
        try {
            dir = Files.createTempDirectory("java12-mismatch");
            Path original = write(dir, "original.txt", "hello world\n");
            Path copy = write(dir, "copy.txt", "hello world\n");
            Path changed = write(dir, "changed.txt", "hello World\n");
            Path prefix = write(dir, "prefix.txt", "hello");
            Path crlf = write(dir, "crlf.txt", "hello world\r\n");
            out.println(compare(original, copy));
            out.println(compare(original, changed) + " ('w' vs 'W')");
            out.println(compare(original, prefix) + " (prefix: the shorter file's size)");
            out.println(compare(original, crlf) + " (\\n vs \\r\\n)");
            out.println(compare(original, original) + " (same path)");
            try {
                mismatch(original, dir.resolve("missing.txt"));
            } catch (IOException e) {
                out.println("missing file -> " + e.getClass().getSimpleName());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            deleteRecursively(dir);
        }
    }

    /** Writes a UTF-8 text file into {@code dir}. */
    private static Path write(Path dir, String name, String text) throws IOException {
        return Files.writeString(dir.resolve(name), text, StandardCharsets.UTF_8);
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

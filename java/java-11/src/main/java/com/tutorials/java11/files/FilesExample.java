package com.tutorials.java11.files;

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;
import java.util.stream.Stream;

/**
 * Small file helpers added in Java 11: {@code Files.readString}, {@code Files.writeString} and
 * {@code Path.of}.
 *
 * <ul>
 *   <li>{@code Files.writeString(path, text, options...)} writes a whole String (UTF-8 by default)
 *       and {@code Files.readString(path)} reads a whole file into one String. Before Java 11 this
 *       took {@code new String(Files.readAllBytes(p), UTF_8)}.</li>
 *   <li>Both have overloads that take a {@link Charset}.</li>
 *   <li>{@code readString} is strict: bytes that are not valid in the charset raise
 *       {@code MalformedInputException} instead of being silently replaced with U+FFFD.</li>
 *   <li>{@code Path.of(first, more...)} is the new home of {@code Paths.get}: same result, but a
 *       factory on the interface itself, like {@code List.of}.</li>
 * </ul>
 * These methods read the whole file into memory: fine for config files and test fixtures, not
 * for gigabyte logs (use {@code Files.lines} or a stream there).
 *
 * <p>Status: Standard (new API in Java 11).
 *
 * @author Animesh Kumar Dubey
 */
public final class FilesExample {

    private FilesExample() {
    }

    /** {@code Path.of} joins the parts with the platform separator, exactly like {@code Paths.get}. */
    public static Path pathOf(String first, String... more) {
        return Path.of(first, more);
    }

    /**
     * Writes {@code text} as UTF-8 (creating or truncating the file) and returns the file.
     *
     * @throws UncheckedIOException if writing fails
     */
    public static Path write(Path file, String text) {
        try {
            return Files.writeString(file, text); // default options: CREATE, TRUNCATE_EXISTING, WRITE
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Appends {@code text}, by passing open options just like {@code Files.write}. */
    public static Path append(Path file, String text) {
        try {
            return Files.writeString(file, text, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Reads a whole file as text in the given charset.
     *
     * @throws IOException including {@code MalformedInputException} when the bytes do not decode
     */
    public static String read(Path file, Charset charset) throws IOException {
        return Files.readString(file, charset);
    }

    /** Prints the walkthrough; only relative names are printed, so the output is deterministic. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 11] Files.readString / Files.writeString / Path.of");
        Path dir = null;
        try {
            dir = Files.createTempDirectory("java11-files");
            Path notes = dir.resolve("notes.txt");
            out.println("Path.of(\"a\", \"b\", \"c.txt\") equals Paths.get(...): "
                    + pathOf("a", "b", "c.txt").equals(java.nio.file.Paths.get("a", "b", "c.txt")));
            write(notes, "first line\n");
            append(notes, "second line, café\n");
            out.println("readString(notes.txt) = " + read(notes, StandardCharsets.UTF_8).replace("\n", "\\n"));
            out.println("file size in bytes = " + Files.size(notes) + " (é takes 2 bytes in UTF-8)");

            // Strictness: 0xFF can never appear in UTF-8, so decoding fails loudly.
            Path broken = dir.resolve("broken.txt");
            Files.write(broken, new byte[] {'o', 'k', (byte) 0xFF});
            try {
                read(broken, StandardCharsets.UTF_8);
                out.println("broken.txt decoded?!");
            } catch (IOException e) {
                out.println("readString(broken.txt) threw " + e.getClass().getSimpleName());
            }
            out.println("same bytes as ISO-8859-1 = " + read(broken, StandardCharsets.ISO_8859_1).length() + " chars");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            deleteRecursively(dir);
        }
    }

    /** Removes a temporary directory tree (deepest entries first). */
    static void deleteRecursively(Path dir) {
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

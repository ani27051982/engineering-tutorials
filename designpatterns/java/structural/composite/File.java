package structural.composite;

import java.util.List;

/**
 * The leaf of the Composite lesson: a named file with a size in bytes.
 *
 * @author Animesh Kumar Dubey
 */
public final class File extends Node {

    private final long sizeBytes;

    /**
     * Creates a file.
     *
     * @param name non-blank, without {@code /}
     * @param sizeBytes size, at least 0
     * @throws IllegalArgumentException for an invalid name or a negative size
     */
    public File(String name, long sizeBytes) {
        super(name);
        if (sizeBytes < 0) {
            throw new IllegalArgumentException("file size must be >= 0, got " + sizeBytes);
        }
        this.sizeBytes = sizeBytes;
    }

    @Override
    public boolean isDirectory() {
        return false;
    }

    @Override
    public long size() {
        return sizeBytes;
    }

    @Override
    public int fileCount() {
        return 1;
    }

    @Override
    public boolean contains(Node node) {
        return node == this;
    }

    /**
     * Always fails: a file cannot have children.
     *
     * @param child ignored
     * @throws UnsupportedOperationException always
     */
    @Override
    public void add(Node child) {
        throw new UnsupportedOperationException(name() + " is a file and cannot have children");
    }

    @Override
    void collect(String ext, String prefix, List<String> out) {
        int dot = name().lastIndexOf('.');
        // dot > 0: a name such as ".txt" whose only dot comes first has no extension.
        if (dot > 0 && name().substring(dot + 1).equals(ext)) {
            out.add(prefix + name());
        }
    }

    @Override
    void appendLines(int depth, List<String> out) {
        out.add("  ".repeat(depth) + name() + " (" + sizeBytes + " B)");
    }
}

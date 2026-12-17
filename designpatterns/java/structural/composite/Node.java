package structural.composite;

import java.util.ArrayList;
import java.util.List;

/**
 * The component of the Composite lesson: what files and directories have in common. Code that
 * holds a {@code Node} never needs to know whether it is one file or a whole tree.
 *
 * <p>This is the "transparent" variant: {@link #add(Node)} is declared here, so callers need no
 * type checks, and a {@link File} refuses it at run time. The class is sealed: the tree rules in
 * {@link Directory#add(Node)} rely on knowing every kind of node.
 *
 * @author Animesh Kumar Dubey
 */
public abstract sealed class Node permits File, Directory {

    private final String name;
    private boolean hasParent;

    /**
     * Validates and stores the name.
     *
     * @param name non-blank, without {@code /}
     * @throws IllegalArgumentException for an invalid name
     */
    Node(String name) {
        if (name == null || name.isBlank() || name.contains("/")) {
            throw new IllegalArgumentException("invalid node name '" + name + "': must be non-blank without '/'");
        }
        this.name = name;
    }

    /**
     * The node's own name (not a path).
     *
     * @return the name
     */
    public final String name() {
        return name;
    }

    /**
     * Whether the node is already inside a directory. A node has at most one parent.
     *
     * @return true once added to a directory
     */
    public final boolean hasParent() {
        return hasParent;
    }

    /** Called by {@link Directory#add(Node)} once every check passed. */
    final void markAttached() {
        hasParent = true;
    }

    /**
     * Whether this is a directory.
     *
     * @return true for a directory, false for a file
     */
    public abstract boolean isDirectory();

    /**
     * Total size in bytes.
     *
     * @return a file's own size, or the sum of a directory's children
     */
    public abstract long size();

    /**
     * Number of files at or below this node; directories are not counted.
     *
     * @return 1 for a file
     */
    public abstract int fileCount();

    /**
     * Whether {@code node} is this node or anywhere below it. Compares identity, not names.
     *
     * @param node the node to look for
     * @return true if found
     */
    public abstract boolean contains(Node node);

    /**
     * Adds a child below this node.
     *
     * @param child the node to add
     * @throws UnsupportedOperationException on a file
     * @throws IllegalStateException on a directory, for a cycle, a second parent or a duplicate name
     */
    public abstract void add(Node child);

    /**
     * Paths of the files below this node whose extension is {@code ext}, in listing order. The
     * extension is the text after the last dot; {@code .txt} and {@code Makefile} have none.
     *
     * @param ext extension without the dot, compared exactly
     * @return paths starting with this node's name, for example {@code home/notes/todo.txt}
     */
    public final List<String> findByExtension(String ext) {
        List<String> out = new ArrayList<>();
        collect(ext, "", out);
        return out;
    }

    /**
     * Indented tree listing, one line per node, two spaces per level of depth.
     *
     * @return for example {@code [src/ (150 B),   main.go (120 B)]}
     */
    public final List<String> listing() {
        List<String> out = new ArrayList<>();
        appendLines(0, out);
        return out;
    }

    /**
     * Recursive step of {@link #findByExtension(String)}.
     *
     * @param ext wanted extension
     * @param prefix path of the parent, ending with {@code /}, or empty
     * @param out where matching paths go
     */
    abstract void collect(String ext, String prefix, List<String> out);

    /**
     * Recursive step of {@link #listing()}.
     *
     * @param depth nesting level, 0 for the node the listing started on
     * @param out where the lines go
     */
    abstract void appendLines(int depth, List<String> out);
}

package structural.composite;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The composite of the lesson: a named container of files and directories. Every operation is
 * answered by asking the children, which is the whole idea of the pattern.
 *
 * <p>Children are always visited in ordinal name order ({@link String#compareTo}, never a
 * locale collator), so listings and searches are deterministic: {@code Build < README < app.bin}.
 *
 * @author Animesh Kumar Dubey
 */
public final class Directory extends Node {

    private final List<Node> children = new ArrayList<>();

    /**
     * Creates an empty directory.
     *
     * @param name non-blank, without {@code /}
     * @throws IllegalArgumentException for an invalid name
     */
    public Directory(String name) {
        super(name);
    }

    /**
     * The direct children, sorted by name. A copy: callers cannot bypass {@link #add(Node)}.
     *
     * @return the children
     */
    public List<Node> children() {
        List<Node> sorted = new ArrayList<>(children);
        sorted.sort(Comparator.comparing(Node::name));
        return sorted;
    }

    @Override
    public boolean isDirectory() {
        return true;
    }

    @Override
    public long size() {
        long total = 0;
        for (Node child : children) {
            total += child.size();
        }
        return total;
    }

    @Override
    public int fileCount() {
        int total = 0;
        for (Node child : children) {
            total += child.fileCount();
        }
        return total;
    }

    @Override
    public boolean contains(Node node) {
        if (node == this) {
            return true;
        }
        for (Node child : children) {
            if (child.contains(node)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Adds a child. The checks keep the structure a tree; a failed add changes nothing.
     *
     * @param child the node to add
     * @throws IllegalStateException if {@code child} is this directory or one of its ancestors (a
     *     directory cannot contain itself), if it already has a parent, or if a child with the same
     *     name exists
     */
    @Override
    public void add(Node child) {
        // "child contains this" covers add(this) and adding an ancestor: either would close a
        // cycle, and size() would then recurse until the stack overflows.
        if (child.contains(this)) {
            throw new IllegalStateException(child.name() + " cannot go inside " + name()
                    + ": a directory cannot contain itself");
        }
        if (child.hasParent()) {
            throw new IllegalStateException(child.name() + " is already inside another directory");
        }
        for (Node existing : children) {
            if (existing.name().equals(child.name())) {
                throw new IllegalStateException(name() + " already has a child named " + child.name());
            }
        }
        children.add(child);
        child.markAttached();
    }

    @Override
    void collect(String ext, String prefix, List<String> out) {
        String here = prefix + name() + "/";
        for (Node child : children()) {
            child.collect(ext, here, out);
        }
    }

    @Override
    void appendLines(int depth, List<String> out) {
        out.add("  ".repeat(depth) + name() + "/ (" + size() + " B)");
        for (Node child : children()) {
            child.appendLines(depth + 1, out);
        }
    }

    /**
     * Runnable demo of the Composite lesson: files and directories are treated alike through
     * {@link Node}, so size, file count, search and listing recurse without the caller checking
     * types. Also shows a leaf refusing children and a cycle being rejected.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=structural.composite.Directory}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Composite: Directory ==");
        Directory root = new Directory("root");
        Directory docs = new Directory("docs");
        docs.add(new File("a.txt", 40));
        docs.add(new File("b.md", 15));
        root.add(docs);
        root.add(new File("c.txt", 5));
        root.add(new File("Makefile", 2));
        System.out.println("build root{docs{a.txt 40, b.md 15}, c.txt 5, Makefile 2}");
        // One call on the root walks the whole tree; a File answers for itself, a Directory sums its children.
        System.out.println("root.size() -> " + root.size() + " bytes, fileCount() -> " + root.fileCount());
        System.out.println("docs.size() -> " + docs.size());
        System.out.println("findByExtension(\"txt\") -> " + root.findByExtension("txt"));
        System.out.println("listing() ->");
        for (String line : root.listing()) {
            System.out.println("  " + line);
        }
        System.out.println("new Directory(\"empty\").size() -> " + new Directory("empty").size());
        try {
            new File("x.txt", 1).add(new File("y.txt", 1));
        } catch (RuntimeException e) {
            System.out.println("file.add(child) -> error: " + e.getMessage());
        }
        try {
            docs.add(root);
        } catch (IllegalStateException e) {
            System.out.println("docs.add(root) -> error: " + e.getMessage());
        }
    }
}

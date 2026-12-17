package unit.structural.composite;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import structural.composite.Directory;
import structural.composite.File;
import structural.composite.Node;

/**
 * Unit tests for FileSystem.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FileSystemTest {

    private static Directory sampleTree() {
        Directory root = new Directory("root");
        Directory docs = new Directory("docs");
        docs.add(new File("a.txt", 40));
        docs.add(new File("b.md", 60));
        root.add(docs);
        root.add(new File("c.txt", 5));
        root.add(new Directory("empty"));
        return root;
    }

    @Test
    void fileAndDirectoryShareTheInterface() {
        List<Node> nodes = List.of(new File("x.txt", 3), sampleTree());
        assertEquals(List.of(3L, 105L), nodes.stream().map(Node::size).toList());
        assertEquals(List.of(1, 3), nodes.stream().map(Node::fileCount).toList());
        assertEquals(List.of(false, true), nodes.stream().map(Node::isDirectory).toList());
    }

    @Test
    void emptyDirectoryHasSizeZero() {
        assertEquals(0, new Directory("empty").size());
        assertEquals(List.of("empty/ (0 B)"), new Directory("empty").listing());
    }

    @Test
    void listingIsSortedOrdinallyAndIndented() {
        Directory root = new Directory("p");
        for (String name : List.of("src", "Build", "README", "app.bin")) {
            root.add(new File(name, 1));
        }
        assertEquals(List.of("p/ (4 B)", "  Build (1 B)", "  README (1 B)", "  app.bin (1 B)", "  src (1 B)"),
                root.listing());
        assertEquals(List.of("Build", "README", "app.bin", "src"), root.children().stream().map(Node::name).toList());
    }

    @Test
    void findByExtensionUsesTheLastDot() {
        Directory root = new Directory("home");
        for (String name : List.of("todo.txt", "notes.txt.bak", ".txt", "Makefile", "TODO.TXT")) {
            root.add(new File(name, 1));
        }
        assertEquals(List.of("home/todo.txt"), root.findByExtension("txt"));
        assertEquals(List.of("home/notes.txt.bak"), root.findByExtension("bak"));
        assertEquals(List.of("a.txt"), new File("a.txt", 1).findByExtension("txt"));
    }

    @Test
    void addingToAFileIsAnError() {
        assertThrows(UnsupportedOperationException.class, () -> new File("a.txt", 1).add(new File("b.txt", 1)));
    }

    @Test
    void aDirectoryCannotContainItself() {
        Directory a = new Directory("a");
        Directory b = new Directory("b");
        Directory c = new Directory("c");
        assertThrows(IllegalStateException.class, () -> a.add(a));
        a.add(b);
        b.add(c);
        assertThrows(IllegalStateException.class, () -> b.add(a));
        assertThrows(IllegalStateException.class, () -> c.add(a));
        assertEquals(List.of("a/ (0 B)", "  b/ (0 B)", "    c/ (0 B)"), a.listing());
        assertTrue(a.contains(c));
        assertFalse(c.contains(a));
    }

    @Test
    void aNodeHasOneParentAndNamesAreUnique() {
        Directory x = new Directory("x");
        Directory y = new Directory("y");
        File f = new File("f.txt", 10);
        x.add(f);
        assertTrue(f.hasParent());
        assertThrows(IllegalStateException.class, () -> y.add(f));
        assertThrows(IllegalStateException.class, () -> x.add(new File("f.txt", 99)));
        assertEquals(List.of(10L, 0L), List.of(x.size(), y.size()));
    }

    @Test
    void invalidNamesAndSizes() {
        assertThrows(IllegalArgumentException.class, () -> new File("", 1));
        assertThrows(IllegalArgumentException.class, () -> new File("  ", 1));
        assertThrows(IllegalArgumentException.class, () -> new Directory("a/b"));
        assertThrows(IllegalArgumentException.class, () -> new File("ok.txt", -1));
    }

    @Test
    void childrenIsACopy() {
        Directory root = sampleTree();
        root.children().clear();
        assertEquals(3, root.fileCount());
    }
}

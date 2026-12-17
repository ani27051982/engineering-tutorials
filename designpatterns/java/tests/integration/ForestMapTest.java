package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import structural.composite.Directory;
import structural.composite.File;
import structural.flyweight.Forest;
import structural.flyweight.TreeFactory;

/**
 * Flyweight + Composite: two regions are forests sharing one TreeFactory, so a type used in both
 * exists once; the map is exported as a file tree with one file per tree, sized by its drawn line.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ForestMapTest {

    private static Directory export(String name, Forest forest) {
        Directory region = new Directory(name);
        List<String> lines = forest.draw();
        for (int i = 0; i < lines.size(); i++) {
            region.add(new File("tree-" + i + ".txt", lines.get(i).length()));
        }
        return region;
    }

    @Test
    void regionsShareTreeTypesAndExportAsATree() {
        TreeFactory factory = new TreeFactory();
        Forest north = new Forest(factory);
        Forest south = new Forest(factory);
        for (int x = 0; x < 3; x++) {
            north.plantTree(x, 0, "Pine", "green", "needles");
        }
        south.plantTree(0, 9, "Pine", "green", "needles");
        south.plantTree(1, 9, "Birch", "white", "papery");

        assertEquals(2, factory.typeCount()); // five trees, two shared types
        assertSame(north.factory().types().get(0), south.factory().types().get(0));

        Directory world = new Directory("world");
        world.add(export("north", north));
        world.add(export("south", south));
        List<String> lines = new ArrayList<>(north.draw());
        lines.addAll(south.draw());
        assertEquals(lines.stream().mapToLong(String::length).sum(), world.size());
        assertEquals(5, world.fileCount());
        assertEquals(List.of("world/ (155 B)", "  north/ (93 B)"), world.listing().subList(0, 2));
        List<String> found = world.findByExtension("txt");
        assertEquals("world/south/tree-1.txt", found.get(found.size() - 1));
    }
}

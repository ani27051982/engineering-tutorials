package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import behavioral.observer.EventBus;
import creational.abstractfactory.UnknownThemeException;
import creational.abstractfactory.WidgetFactories;
import creational.abstractfactory.WidgetFactory;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import structural.composite.Directory;
import structural.composite.File;

/**
 * Composite + Abstract Factory + Observer: a file tree shown as widgets of one theme. A
 * "theme.changed" event on the EventBus swaps the factory; no widget of the old theme survives.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ThemedFileBrowserTest {

    /** Renders the text files of a tree as checkboxes, plus an "Open" button, in the current theme. */
    private static final class FileBrowser {
        private final Directory root;
        private final Set<String> selected = new HashSet<>();
        private WidgetFactory factory;

        FileBrowser(Directory root, WidgetFactory factory) {
            this.root = root;
            this.factory = factory;
        }

        void onThemeChanged(String topic, String theme) {
            factory = WidgetFactories.factoryFor(theme);
        }

        List<String> render() {
            List<String> lines = new ArrayList<>();
            lines.add(factory.createButton("Open (" + root.fileCount() + " files, " + root.size() + " B)").render());
            for (String path : root.findByExtension("txt")) {
                lines.add(factory.createCheckbox(path, selected.contains(path)).render());
            }
            return lines;
        }
    }

    private static Directory buildTree() {
        Directory root = new Directory("home");
        Directory notes = new Directory("notes");
        notes.add(new File("todo.txt", 12));
        notes.add(new File("ideas.md", 30));
        root.add(notes);
        root.add(new File("plan.txt", 8));
        return root;
    }

    @Test
    void browserFollowsThemeEvents() {
        EventBus<String> bus = new EventBus<>();
        FileBrowser browser = new FileBrowser(buildTree(), WidgetFactories.factoryFor("light"));
        browser.selected.add("home/plan.txt");
        bus.subscribe(browser::onThemeChanged, "theme.changed");

        assertEquals(List.of("[Light Button: Open (3 files, 50 B)]", "[Light Checkbox: _ home/notes/todo.txt]",
                "[Light Checkbox: x home/plan.txt]"), browser.render());
        bus.publish("theme.changed", "Dark");
        List<String> lines = browser.render();
        assertTrue(lines.stream().allMatch(l -> l.startsWith("[Dark ")), lines.toString());
        assertEquals("[Dark Checkbox: x home/plan.txt]", lines.get(2));
    }

    @Test
    void unknownThemeEventReachesThePublisherAndKeepsTheOldTheme() {
        EventBus<String> bus = new EventBus<>();
        FileBrowser browser = new FileBrowser(buildTree(), WidgetFactories.factoryFor("dark"));
        bus.subscribe(browser::onThemeChanged, "theme.changed");
        assertThrows(UnknownThemeException.class, () -> bus.publish("theme.changed", "neon"));
        assertTrue(browser.render().get(0).startsWith("[Dark Button"));
    }
}

package unit.behavioral.memento;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import behavioral.memento.Editor;
import behavioral.memento.History;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for Editor.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class EditorTest {

    private final Editor editor = new Editor();

    @Test
    void typeInsertsAtCursor() {
        editor.type("held");
        editor.moveTo(2);
        editor.type("LLO WOR");
        assertEquals("heLLO WORld", editor.text());
        assertEquals(9, editor.cursor());
    }

    @Test
    void moveToBounds() {
        editor.type("abc");
        editor.moveTo(0);
        editor.moveTo(3);
        assertThrows(IllegalArgumentException.class, () -> editor.moveTo(-1));
        assertThrows(IllegalArgumentException.class, () -> editor.moveTo(4));
        assertEquals(3, editor.cursor());
    }

    @Test
    void backspaceDeletesBeforeCursorAndClamps() {
        editor.type("abcdef");
        editor.moveTo(4);
        editor.backspace(2);
        assertEquals("abef", editor.text());
        assertEquals(2, editor.cursor());
        editor.backspace(10);
        assertEquals("ef", editor.text());
        assertEquals(0, editor.cursor());
        assertThrows(IllegalArgumentException.class, () -> editor.backspace(-1));
    }

    @Test
    void saveAndRestoreRoundTrip() {
        editor.type("Hello");
        editor.moveTo(1);
        Editor.Snapshot snap = editor.save();
        editor.type("XYZ");
        editor.restore(snap);
        assertEquals("Hello", editor.text());
        assertEquals(1, editor.cursor());
    }

    @Test
    void snapshotFromAnotherEditorIsRejected() {
        Editor other = new Editor();
        other.type("theirs");
        assertThrows(IllegalArgumentException.class, () -> editor.restore(other.save()));
        assertEquals("", editor.text());
    }

    @Test
    void snapshotExposesNothingToTheCaretaker() {
        // No public constructor, no public fields, and no public methods beyond Object's toString.
        Class<Editor.Snapshot> type = Editor.Snapshot.class;
        assertEquals(0, type.getConstructors().length);
        assertEquals(0, type.getFields().length);
        for (Field f : type.getDeclaredFields()) {
            assertTrue(Modifier.isPrivate(f.getModifiers()) && Modifier.isFinal(f.getModifiers()), f.getName());
        }
        List<String> publicMethods = Arrays.stream(type.getDeclaredMethods())
                .filter(m -> Modifier.isPublic(m.getModifiers()))
                .map(Method::getName)
                .toList();
        assertEquals(List.of("toString"), publicMethods);
        for (Constructor<?> c : type.getDeclaredConstructors()) {
            assertTrue(Modifier.isPrivate(c.getModifiers()));
        }
        editor.type("secret");
        assertFalse(editor.save().toString().contains("secret"));
    }

    @Test
    void historyIsLifoAndDropsTheOldest() {
        History<Editor.Snapshot> history = new History<>(2);
        Editor.Snapshot[] snaps = new Editor.Snapshot[3];
        String[] words = {"a", "b", "c"};
        for (int i = 0; i < 3; i++) {
            editor.type(words[i]);
            snaps[i] = editor.save();
            history.push(snaps[i]);
        }
        assertEquals(2, history.size());
        assertSame(snaps[2], history.pop());
        assertSame(snaps[1], history.pop());
        assertTrue(history.isEmpty());
    }

    @Test
    void popOnEmptyHistoryIsAnError() {
        assertThrows(IllegalStateException.class, () -> new History<Editor.Snapshot>(1).pop());
    }

    @Test
    void historyRejectsSizeBelowOne() {
        assertThrows(IllegalArgumentException.class, () -> new History<Editor.Snapshot>(0));
    }

    @Test
    void historyIsGenericAndNeverInspectsItsItems() {
        History<Object> history = new History<>(3);
        Object token = new Object();
        history.push(token);
        assertSame(token, history.pop());
    }
}

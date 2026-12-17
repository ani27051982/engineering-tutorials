package unit.behavioral.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import behavioral.command.AppendCommand;
import behavioral.command.CommandHistory;
import behavioral.command.DeleteCommand;
import behavioral.command.TextEditor;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for CommandHistory.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CommandHistoryTest {

    private final TextEditor editor = new TextEditor();
    private final CommandHistory history = new CommandHistory();

    @Test
    void appendUndoRedo() {
        history.execute(new AppendCommand(editor, "Hello"));
        history.execute(new AppendCommand(editor, " World"));
        assertEquals("Hello World", editor.text());
        history.undo();
        assertEquals("Hello", editor.text());
        history.redo();
        assertEquals("Hello World", editor.text());
    }

    @Test
    void deleteRemembersWhatItRemoved() {
        history.execute(new AppendCommand(editor, "abc"));
        history.execute(new DeleteCommand(editor, 10)); // more than the length
        assertEquals("", editor.text());
        history.undo();
        assertEquals("abc", editor.text());
    }

    @Test
    void emptyHistoryIsANoOp() {
        assertFalse(history.undo());
        assertFalse(history.redo());
        assertEquals("", editor.text());
    }

    @Test
    void newCommandClearsRedo() {
        history.execute(new AppendCommand(editor, "x"));
        history.undo();
        assertTrue(history.canRedo());
        history.execute(new AppendCommand(editor, "y"));
        assertFalse(history.canRedo());
        assertFalse(history.redo());
        assertEquals("y", editor.text());
    }

    @Test
    void negativeDeleteIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new DeleteCommand(editor, -1));
        assertThrows(IllegalArgumentException.class, () -> editor.deleteLast(-1));
    }
}

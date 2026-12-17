package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import behavioral.command.Command;
import behavioral.command.CommandHistory;
import behavioral.memento.Editor;
import java.util.function.Consumer;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The command lesson's {@link CommandHistory} drives the memento {@link Editor}. Each command saves
 * a snapshot before it runs and restores it on undo, so no command needs a hand-written inverse:
 * the alternative the command README mentions.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class MementoDrivenByCommandTest {

    /** A command whose undo restores the snapshot taken before execute. */
    private static final class SnapshotCommand implements Command {
        private final Editor editor;
        private final Consumer<Editor> action;
        private Editor.Snapshot before;

        SnapshotCommand(Editor editor, Consumer<Editor> action) {
            this.editor = editor;
            this.action = action;
        }

        @Override
        public void execute() {
            Editor.Snapshot snapshot = editor.save();
            action.accept(editor); // throws before anything is recorded
            before = snapshot;
        }

        @Override
        public void undo() {
            editor.restore(before);
        }
    }

    private final Editor editor = new Editor();
    private final CommandHistory history = new CommandHistory();

    private void run(Consumer<Editor> action) {
        history.execute(new SnapshotCommand(editor, action));
    }

    private void expect(String text, int cursor) {
        assertEquals(text, editor.text());
        assertEquals(cursor, editor.cursor());
    }

    @Test
    void undoAndRedoThroughSnapshots() {
        run(e -> e.type("world"));
        run(e -> e.moveTo(0));
        run(e -> e.type("hello "));
        expect("hello world", 6);
        history.undo();
        expect("world", 0);
        history.undo();
        expect("world", 5);
        history.redo();
        history.redo();
        expect("hello world", 6);
    }

    @Test
    void failedCommandIsNotRecordedAndEditorIsUnchanged() {
        run(e -> e.type("abc"));
        assertThrows(IllegalArgumentException.class, () -> run(e -> e.moveTo(99)));
        expect("abc", 3);
        history.undo();
        expect("", 0);
        assertFalse(history.canUndo());
    }

    @Test
    void backspacePastTheStartIsUndoneExactly() {
        run(e -> e.type("abc"));
        run(e -> e.backspace(10));
        expect("", 0);
        history.undo();
        expect("abc", 3);
    }
}

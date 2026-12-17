package behavioral.command;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * The invoker: runs commands and keeps the undo and redo stacks.
 *
 * <p>Rules (identical in every language of this repo):
 * <ul>
 *   <li>a new command clears the redo stack, because the redo history no longer follows from the
 *       current state;</li>
 *   <li>undo or redo with an empty stack is a no-op;</li>
 *   <li>a command whose {@code execute} throws is not recorded, so undo never reverts something
 *       that did not happen.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class CommandHistory {

    private final Deque<Command> undoStack = new ArrayDeque<>();
    private final Deque<Command> redoStack = new ArrayDeque<>();

    /** Creates an empty history. */
    public CommandHistory() {
        // empty stacks
    }

    /**
     * Executes a command and records it for undo.
     *
     * @param command the command to run
     */
    public void execute(Command command) {
        command.execute(); // if this throws, nothing below runs and the history is untouched
        undoStack.push(command);
        redoStack.clear();
    }

    /**
     * Undoes the most recent command.
     *
     * @return true if something was undone
     */
    public boolean undo() {
        Command command = undoStack.poll();
        if (command == null) {
            return false;
        }
        command.undo();
        redoStack.push(command);
        return true;
    }

    /**
     * Re-applies the most recently undone command.
     *
     * @return true if something was redone
     */
    public boolean redo() {
        Command command = redoStack.poll();
        if (command == null) {
            return false;
        }
        command.execute();
        undoStack.push(command);
        return true;
    }

    /**
     * Whether {@link #undo()} would do anything.
     *
     * @return true if the undo stack is not empty
     */
    public boolean canUndo() {
        return !undoStack.isEmpty();
    }

    /**
     * Whether {@link #redo()} would do anything.
     *
     * @return true if the redo stack is not empty
     */
    public boolean canRedo() {
        return !redoStack.isEmpty();
    }

    /**
     * Runnable demo of the Command lesson: edits are command objects, so the history can undo and
     * redo them in order; a new command clears the redo stack; undo on an empty history returns
     * false; an invalid command is rejected before it is recorded.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=behavioral.command.CommandHistory}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Command: CommandHistory ==");
        TextEditor editor = new TextEditor();
        CommandHistory history = new CommandHistory();
        history.execute(new AppendCommand(editor, "Hello"));
        history.execute(new AppendCommand(editor, ", world"));
        System.out.println("append \"Hello\", append \", world\" -> \"" + editor.text() + "\"");
        history.execute(new DeleteCommand(editor, 7));
        System.out.println("delete 7 -> \"" + editor.text() + "\"");
        // Each command remembers what it needs to reverse itself (DeleteCommand keeps the removed text).
        history.undo();
        System.out.println("undo -> \"" + editor.text() + "\"");
        history.undo();
        System.out.println("undo -> \"" + editor.text() + "\", canRedo=" + history.canRedo());
        history.redo();
        System.out.println("redo -> \"" + editor.text() + "\"");
        // A fresh command forks history: the old redo branch is gone.
        history.execute(new AppendCommand(editor, "!"));
        System.out.println("append \"!\" -> \"" + editor.text() + "\", canRedo=" + history.canRedo());
        while (history.undo()) {
            // undo everything
        }
        System.out.println("undo until empty -> \"" + editor.text() + "\", undo() now returns " + history.undo());
        try {
            history.execute(new DeleteCommand(editor, -1));
        } catch (IllegalArgumentException e) {
            System.out.println("DeleteCommand(-1) -> error: " + e.getMessage() + ", canUndo=" + history.canUndo());
        }
    }
}

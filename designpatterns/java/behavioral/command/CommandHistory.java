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
}

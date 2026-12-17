package behavioral.command;

/**
 * Deletes up to {@code n} characters from the end. It remembers what it actually removed (which
 * may be less than {@code n}) so undo restores exactly that text.
 *
 * @author Animesh Kumar Dubey
 */
public final class DeleteCommand implements Command {

    private final TextEditor editor;
    private final int count;
    private String removed = "";

    /**
     * Creates the command.
     *
     * @param editor receiver
     * @param count characters to delete, not negative
     * @throws IllegalArgumentException if {@code count} is negative
     */
    public DeleteCommand(TextEditor editor, int count) {
        if (count < 0) {
            throw new IllegalArgumentException("count must not be negative");
        }
        this.editor = editor;
        this.count = count;
    }

    @Override
    public void execute() {
        removed = editor.deleteLast(count);
    }

    @Override
    public void undo() {
        editor.append(removed);
    }
}

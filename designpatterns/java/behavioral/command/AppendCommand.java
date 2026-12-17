package behavioral.command;

/**
 * Appends text; undo removes exactly that many characters from the end.
 *
 * @author Animesh Kumar Dubey
 */
public final class AppendCommand implements Command {

    private final TextEditor editor;
    private final String text;

    /**
     * Creates the command.
     *
     * @param editor receiver
     * @param text text to append
     */
    public AppendCommand(TextEditor editor, String text) {
        this.editor = editor;
        this.text = text;
    }

    @Override
    public void execute() {
        editor.append(text);
    }

    @Override
    public void undo() {
        editor.deleteLast(text.length());
    }
}

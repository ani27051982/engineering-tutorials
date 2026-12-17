package behavioral.command;

/**
 * The receiver: a tiny text buffer. It knows how to change text but nothing about undo; that
 * knowledge lives in the commands.
 *
 * @author Animesh Kumar Dubey
 */
public final class TextEditor {

    private final StringBuilder text = new StringBuilder();

    /** Creates an empty editor. */
    public TextEditor() {
        // empty buffer
    }

    /**
     * Current text.
     *
     * @return the buffer contents
     */
    public String text() {
        return text.toString();
    }

    /**
     * Appends at the end.
     *
     * @param s text to append
     */
    public void append(String s) {
        text.append(s);
    }

    /**
     * Removes up to {@code n} characters from the end.
     *
     * @param n characters to remove, not negative
     * @return the removed text (shorter than {@code n} when the buffer was shorter)
     * @throws IllegalArgumentException if {@code n} is negative
     */
    public String deleteLast(int n) {
        if (n < 0) {
            throw new IllegalArgumentException("cannot delete a negative count: " + n);
        }
        int start = Math.max(0, text.length() - n);
        String removed = text.substring(start);
        text.setLength(start);
        return removed;
    }
}

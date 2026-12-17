package behavioral.memento;

/**
 * The originator of the Memento pattern: a text buffer with a cursor that can save its state into
 * an opaque {@link Snapshot} and restore it later.
 *
 * <p>Positions are {@code char} indices (UTF-16 code units); the shared fixtures are ASCII.
 * Behaviour matches {@code memento.json}.
 *
 * @author Animesh Kumar Dubey
 */
public final class Editor {

    private String text = "";
    private int cursor;

    /**
     * The memento. Its fields are private and it has no accessors, so a caretaker such as
     * {@link History} can store and return it but never read or change it. Because the class is
     * nested in {@link Editor}, the Java language lets {@code Editor} (and nothing else) read those
     * private fields: exactly the access rule the pattern asks for.
     */
    public static final class Snapshot {

        private final Editor owner;
        private final String text; // String is immutable: later edits cannot reach the copy
        private final int cursor;

        private Snapshot(Editor owner, String text, int cursor) {
            this.owner = owner;
            this.text = text;
            this.cursor = cursor;
        }

        /**
         * Describes the snapshot without revealing its contents.
         *
         * @return a fixed label
         */
        @Override
        public String toString() {
            return "Snapshot";
        }
    }

    /** Creates an empty editor with the cursor at 0. */
    public Editor() {
        // empty buffer
    }

    /**
     * The current text.
     *
     * @return the buffer contents
     */
    public String text() {
        return text;
    }

    /**
     * The cursor position (0 = before the first character).
     *
     * @return the cursor
     */
    public int cursor() {
        return cursor;
    }

    /**
     * Inserts {@code s} at the cursor and moves the cursor past it.
     *
     * @param s text to insert
     */
    public void type(String s) {
        text = text.substring(0, cursor) + s + text.substring(cursor);
        cursor += s.length();
    }

    /**
     * Moves the cursor.
     *
     * @param position new position, {@code 0..text().length()}
     * @throws IllegalArgumentException outside that range (nothing changes)
     */
    public void moveTo(int position) {
        if (position < 0 || position > text.length()) {
            throw new IllegalArgumentException("position " + position + " is outside 0.." + text.length());
        }
        cursor = position;
    }

    /**
     * Deletes up to {@code count} characters before the cursor.
     *
     * @param count characters to delete, not negative
     * @throws IllegalArgumentException if {@code count} is negative
     */
    public void backspace(int count) {
        if (count < 0) {
            throw new IllegalArgumentException("count must not be negative: " + count);
        }
        int start = Math.max(0, cursor - count);
        text = text.substring(0, start) + text.substring(cursor);
        cursor = start;
    }

    /**
     * Captures text and cursor.
     *
     * @return an opaque snapshot
     */
    public Snapshot save() {
        return new Snapshot(this, text, cursor);
    }

    /**
     * Puts text and cursor back exactly as they were when {@code snapshot} was taken.
     *
     * @param snapshot a snapshot taken from this editor
     * @throws IllegalArgumentException if it was taken from another editor
     */
    public void restore(Snapshot snapshot) {
        if (snapshot.owner != this) {
            throw new IllegalArgumentException("snapshot belongs to a different editor");
        }
        text = snapshot.text;
        cursor = snapshot.cursor;
    }

    /**
     * Runnable demo of the Memento lesson: the editor saves opaque snapshots of its text and cursor,
     * a bounded {@link History} keeps the newest ones, and restoring brings back an exact earlier
     * state. Shows the size bound dropping the oldest snapshot and the errors for an empty history
     * and a snapshot from another editor.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=behavioral.memento.Editor}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Memento: Editor ==");
        Editor editor = new Editor();
        History<Snapshot> history = new History<>(2);
        editor.type("Hello");
        history.push(editor.save());
        System.out.println("type \"Hello\", save -> text=\"" + editor.text() + "\", cursor=" + editor.cursor());
        editor.moveTo(0);
        editor.type(">> ");
        history.push(editor.save());
        System.out.println("moveTo(0), type \">> \", save -> text=\"" + editor.text() + "\", cursor=" + editor.cursor());
        editor.moveTo(editor.text().length());
        editor.type(" World");
        history.push(editor.save());
        // maxSize 2: the "Hello" snapshot was the oldest, so it is gone now.
        System.out.println("type \" World\", save -> text=\"" + editor.text() + "\", history size " + history.size());
        editor.backspace(6);
        System.out.println("backspace(6) -> text=\"" + editor.text() + "\"");
        // The snapshot is opaque: callers can store it but cannot read or edit what is inside.
        Snapshot snapshot = history.pop();
        System.out.println("pop() -> " + snapshot + " (opaque)");
        editor.restore(snapshot);
        System.out.println("restore -> text=\"" + editor.text() + "\", cursor=" + editor.cursor());
        editor.restore(history.pop());
        System.out.println("restore older -> text=\"" + editor.text() + "\", cursor=" + editor.cursor());
        try {
            history.pop();
        } catch (IllegalStateException e) {
            System.out.println("pop() on empty history -> error: " + e.getMessage());
        }
        try {
            editor.restore(new Editor().save());
        } catch (IllegalArgumentException e) {
            System.out.println("restore(another editor's snapshot) -> error: " + e.getMessage());
        }
    }
}

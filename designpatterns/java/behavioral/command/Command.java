package behavioral.command;

/**
 * A request turned into an object, so it can be stored, undone and redone: the Command pattern.
 *
 * <p>Contract: {@link #undo()} is only called after a successful {@link #execute()}, and must put
 * the receiver back exactly as it was. {@link #execute()} may be called again after an undo (redo).
 * If {@code execute} throws, the receiver must be unchanged.
 *
 * @author Animesh Kumar Dubey
 */
public interface Command {

    /** Performs the action on the receiver. */
    void execute();

    /** Reverts the effect of the last {@link #execute()}. */
    void undo();
}

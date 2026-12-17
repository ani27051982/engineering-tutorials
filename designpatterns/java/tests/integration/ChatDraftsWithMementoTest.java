package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import behavioral.mediator.ChatRoom;
import behavioral.mediator.MembershipException;
import behavioral.mediator.User;
import behavioral.memento.Editor;
import behavioral.memento.History;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Messages composed in the memento {@link Editor} and sent through the mediator {@link ChatRoom}.
 * A typo is undone through {@link History}; a draft the room rejects is restored from the snapshot
 * taken just before sending, instead of being lost.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ChatDraftsWithMementoTest {

    /** A user's message box: editing with undo, then send-and-clear. */
    private static final class ComposeBox {
        final User user;
        final Editor editor = new Editor();
        final History<Editor.Snapshot> history = new History<>(10);

        ComposeBox(User user) {
            this.user = user;
        }

        void checkpoint() {
            history.push(editor.save());
        }

        void undo() {
            editor.restore(history.pop());
        }

        void sendTo(String recipient) {
            Editor.Snapshot beforeSend = editor.save();
            String text = editor.text();
            editor.moveTo(text.length());
            editor.backspace(text.length()); // clear the box, as chat apps do
            try {
                user.sendTo(recipient, text);
            } catch (MembershipException e) {
                editor.restore(beforeSend); // the draft is not lost
                throw e;
            }
        }
    }

    private final ChatRoom room = new ChatRoom();
    private final User alice = new User("alice", room);
    private final User bob = new User("bob", room);

    ChatDraftsWithMementoTest() {
        room.join(alice);
        room.join(bob);
    }

    @Test
    void undoATypoThenBroadcastTheCorrectedDraft() {
        ComposeBox box = new ComposeBox(alice);
        box.editor.type("Meeting at ");
        box.checkpoint();
        box.editor.type("13:00 sharp");
        box.undo();
        box.editor.type("14:00");
        assertEquals(1, alice.send(box.editor.text()));
        assertEquals(List.of("alice: Meeting at 14:00"), bob.received());
    }

    @Test
    void rejectedDirectMessageRestoresTheDraft() {
        ComposeBox box = new ComposeBox(alice);
        box.editor.type("see you soon");
        assertThrows(MembershipException.class, () -> box.sendTo("carol"));
        assertEquals("see you soon", box.editor.text());
        assertEquals("see you soon".length(), box.editor.cursor());
        box.sendTo("bob");
        assertEquals(List.of("alice (direct): see you soon"), bob.received());
        assertEquals("", box.editor.text());
    }

    @Test
    void recipientLeavingMidConversationKeepsTheDraft() {
        ComposeBox box = new ComposeBox(alice);
        box.editor.type("first");
        box.sendTo("bob");
        room.leave(bob);
        box.editor.type("second");
        assertThrows(MembershipException.class, () -> box.sendTo("bob"));
        assertEquals("second", box.editor.text());
        assertEquals(List.of("alice (direct): first"), bob.received());
    }
}

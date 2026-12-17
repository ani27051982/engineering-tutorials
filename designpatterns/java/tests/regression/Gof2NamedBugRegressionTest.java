package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import behavioral.chainofresponsibility.ApprovalResult;
import behavioral.chainofresponsibility.Approver;
import behavioral.iterator.PagedSongApi;
import behavioral.iterator.PaginatedIterator;
import behavioral.iterator.Playlist;
import behavioral.iterator.ReverseIterator;
import behavioral.iterator.Song;
import behavioral.mediator.ChatRoom;
import behavioral.mediator.User;
import behavioral.memento.Editor;
import behavioral.memento.History;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Bugs in chain of responsibility, iterator, mediator and memento that are easy to reintroduce.
 * Each test name says which bug it guards against.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class Gof2NamedBugRegressionTest {

    @Test
    void chainLimitIsInclusiveSoExactLimitIsNotEscalated() {
        // Bug: amount < limit sent exactly 1,000.00 to the manager.
        assertEquals("TeamLead", Approver.defaultChain().approve(100_000).approvedBy());
        assertEquals("Manager", Approver.defaultChain().approve(500_000).approvedBy());
    }

    @Test
    void chainRejectionStillReportsEveryHandlerWalked() {
        // Bug: the end of the chain returned a fresh, empty path when rejecting.
        ApprovalResult r = Approver.defaultChain().approve(Long.MAX_VALUE);
        assertEquals(ApprovalResult.REJECTED, r.approvedBy());
        assertEquals(List.of("TeamLead", "Manager", "Director"), r.path());
    }

    @Test
    void filterHasNextMustNotConsumeAMatch() {
        // Bug: hasNext() pulled the next match from the source and dropped it.
        Playlist p = new Playlist();
        for (String t : List.of("A", "B", "C")) {
            p.add(t, "rock");
        }
        Iterator<Song> it = p.genreIterator("rock");
        List<String> seen = new ArrayList<>();
        while (it.hasNext() && it.hasNext()) {
            seen.add(it.next().title());
        }
        assertEquals(List.of("A", "B", "C"), seen);
    }

    @Test
    void reverseIteratorMustIncludeTheFirstElement() {
        // Bug: stopping at pos > 0 instead of pos >= 0 skipped index 0.
        List<String> got = new ArrayList<>();
        new ReverseIterator<>(List.of("first", "second")).forEachRemaining(got::add);
        assertEquals(List.of("second", "first"), got);
    }

    @Test
    void paginatedIteratorMustNotFetchEagerlyOrPastTheEnd() {
        // Bug: loading every page in the constructor, or asking for one more empty page.
        PagedSongApi api = new PagedSongApi(Collections.nCopies(4, new Song("s", "pop")), 2);
        PaginatedIterator it = new PaginatedIterator(api);
        assertEquals(0, api.fetchCount());
        int n = 0;
        while (it.hasNext()) {
            it.next();
            n++;
        }
        assertEquals(4, n);
        assertFalse(it.hasNext());
        assertEquals(2, api.fetchCount());
    }

    @Test
    void broadcastMustNotEchoToTheSender() {
        // Bug: looping over every member delivered the sender's own message back to it.
        ChatRoom room = new ChatRoom();
        User alice = new User("alice", room);
        room.join(alice);
        room.join(new User("bob", room));
        assertEquals(1, alice.send("hi"));
        assertEquals(List.of(), alice.received());
    }

    @Test
    void historyOverflowDropsTheOldestNotTheNewest() {
        // Bug: removeFirst() on a push-to-head deque dropped the newest snapshot.
        Editor editor = new Editor();
        History<Editor.Snapshot> history = new History<>(2);
        for (String w : List.of("one ", "two ", "three")) {
            editor.type(w);
            history.push(editor.save());
        }
        editor.type("!");
        editor.restore(history.pop());
        assertEquals("one two three", editor.text());
    }

    @Test
    void snapshotMustNotChangeWhenTheEditorChanges() {
        // Bug: a snapshot holding the editor's StringBuilder saw every later edit.
        Editor editor = new Editor();
        editor.type("draft");
        Editor.Snapshot snap = editor.save();
        editor.backspace(5);
        editor.type("rewritten");
        editor.restore(snap);
        assertEquals("draft", editor.text());
        assertEquals(5, editor.cursor());
    }
}

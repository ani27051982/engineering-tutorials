package unit.behavioral.mediator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import behavioral.mediator.ChatMediator;
import behavioral.mediator.ChatRoom;
import behavioral.mediator.MembershipException;
import behavioral.mediator.User;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for ChatRoom.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ChatRoomTest {

    private final ChatRoom room = new ChatRoom();

    private Map<String, User> join(String... names) {
        Map<String, User> users = new LinkedHashMap<>();
        for (String n : names) {
            User u = new User(n, room);
            room.join(u);
            users.put(n, u);
        }
        return users;
    }

    @Test
    void broadcastReachesEveryoneButTheSender() {
        Map<String, User> u = join("alice", "bob", "carol");
        assertEquals(2, u.get("alice").send("hi"));
        assertEquals(List.of(), u.get("alice").received());
        assertEquals(List.of("alice: hi"), u.get("bob").received());
        assertEquals(List.of("alice: hi"), u.get("carol").received());
    }

    @Test
    void directMessageReachesOnlyTheRecipient() {
        Map<String, User> u = join("alice", "bob", "carol");
        u.get("alice").sendTo("bob", "psst");
        assertEquals(List.of("alice (direct): psst"), u.get("bob").received());
        assertEquals(List.of(), u.get("carol").received());
    }

    @Test
    void joinTwiceAndLeaveTwiceAreErrors() {
        Map<String, User> u = join("alice");
        assertThrows(MembershipException.class, () -> room.join(u.get("alice")));
        assertThrows(MembershipException.class, () -> room.join(new User("alice", room)));
        room.leave(u.get("alice"));
        assertThrows(MembershipException.class, () -> room.leave(u.get("alice")));
    }

    @Test
    void outsiderCannotSendOrBeMessaged() {
        Map<String, User> u = join("alice");
        User mallory = new User("mallory", room);
        assertThrows(MembershipException.class, () -> mallory.send("spam"));
        assertThrows(MembershipException.class, () -> mallory.sendTo("alice", "spam"));
        assertThrows(MembershipException.class, () -> u.get("alice").sendTo("mallory", "hello?"));
        assertEquals(List.of(), u.get("alice").received());
    }

    @Test
    void impostorWithAMembersNameCannotSpeakForThem() {
        Map<String, User> u = join("alice", "bob");
        User impostor = new User("alice", room);
        assertThrows(MembershipException.class, () -> impostor.send("I am alice"));
        assertThrows(MembershipException.class, () -> room.leave(impostor));
        assertEquals(List.of(), u.get("bob").received());
    }

    @Test
    void directMessageToYourselfIsRejected() {
        Map<String, User> u = join("alice");
        assertThrows(IllegalArgumentException.class, () -> u.get("alice").sendTo("alice", "note"));
    }

    @Test
    void leftUserKeepsHistoryAndRejoinsAtTheEnd() {
        Map<String, User> u = join("alice", "bob", "carol");
        u.get("bob").send("one");
        room.leave(u.get("alice"));
        u.get("bob").send("two");
        room.join(u.get("alice"));
        assertEquals(List.of("bob", "carol", "alice"), room.members());
        u.get("bob").send("three");
        assertEquals(List.of("bob: one", "bob: three"), u.get("alice").received());
    }

    @Test
    void receivedIsAnImmutableCopy() {
        Map<String, User> u = join("alice", "bob");
        u.get("alice").send("x");
        assertThrows(UnsupportedOperationException.class, () -> u.get("bob").received().clear());
    }

    @Test
    void memberLeavingDuringDeliveryDoesNotBreakBroadcast() {
        User alice = new User("alice", room);
        User quitter = new User("q", room) {
            @Override
            public void receive(String message) {
                super.receive(message);
                room.leave(this);
            }
        };
        User carol = new User("carol", room);
        room.join(alice);
        room.join(quitter);
        room.join(carol);
        assertEquals(2, alice.send("bye"));
        assertEquals(List.of("alice: bye"), carol.received());
        assertEquals(List.of("alice", "carol"), room.members());
    }

    @Test
    void userDependsOnlyOnTheMediatorInterface() {
        List<String> sent = new ArrayList<>();
        ChatMediator recorder = new ChatMediator() {
            @Override
            public int broadcast(User sender, String text) {
                sent.add(sender.name() + ":" + text);
                return 0;
            }

            @Override
            public void direct(User sender, String recipientName, String text) {
                sent.add(sender.name() + "->" + recipientName);
            }
        };
        User alice = new User("alice", recorder);
        alice.send("hi");
        alice.sendTo("bob", "x");
        assertEquals(List.of("alice:hi", "alice->bob"), sent);
    }
}

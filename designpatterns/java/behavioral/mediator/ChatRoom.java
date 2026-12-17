package behavioral.mediator;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The concrete mediator: owns membership and decides who receives what.
 *
 * <p>Members are kept in join order ({@link LinkedHashMap}), which is also delivery order; lookup
 * is by name. Rules match {@code mediator.json}. Not thread-safe; a real chat server would
 * synchronise or confine the room to one thread.
 *
 * @author Animesh Kumar Dubey
 */
public final class ChatRoom implements ChatMediator {

    private final Map<String, User> members = new LinkedHashMap<>();

    /** Creates an empty room. */
    public ChatRoom() {
        // nobody has joined yet
    }

    /**
     * Adds a member.
     *
     * @param user the user joining
     * @throws MembershipException if a member with that name is already in the room
     */
    public void join(User user) {
        if (members.containsKey(user.name())) {
            throw new MembershipException(user.name() + " is already in the room");
        }
        members.put(user.name(), user);
    }

    /**
     * Removes a member; it keeps the messages it already received.
     *
     * @param user the member leaving
     * @throws MembershipException if {@code user} is not a member
     */
    public void leave(User user) {
        requireMember(user);
        members.remove(user.name());
    }

    /**
     * Member names in join order.
     *
     * @return an immutable list
     */
    public List<String> members() {
        return List.copyOf(members.keySet());
    }

    @Override
    public int broadcast(User sender, String text) {
        requireMember(sender);
        // Copy first: a receive() that makes someone leave must not change the map we walk
        // (that would throw ConcurrentModificationException).
        List<User> recipients = new ArrayList<>();
        for (User u : members.values()) {
            if (u != sender) {
                recipients.add(u);
            }
        }
        for (User u : recipients) {
            u.receive(sender.name() + ": " + text);
        }
        return recipients.size();
    }

    @Override
    public void direct(User sender, String recipientName, String text) {
        requireMember(sender);
        User recipient = members.get(recipientName);
        if (recipient == null) {
            throw new MembershipException(recipientName + " is not in the room");
        }
        if (recipient == sender) {
            throw new IllegalArgumentException("cannot send a direct message to yourself");
        }
        recipient.receive(sender.name() + " (direct): " + text);
    }

    // Identity, not just the name: an outsider sharing a member's name must not speak for them.
    private void requireMember(User user) {
        if (members.get(user.name()) != user) {
            throw new MembershipException(user.name() + " is not in the room");
        }
    }

    /**
     * Runnable demo of the Mediator lesson: users never hold references to each other; every
     * message goes through the room, which broadcasts or routes it. Shows join, broadcast, a direct
     * message, leaving, and the errors for a non-member recipient and a duplicate join.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=behavioral.mediator.ChatRoom}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Mediator: ChatRoom ==");
        ChatRoom room = new ChatRoom();
        User alice = new User("alice", room);
        User bob = new User("bob", room);
        User carol = new User("carol", room);
        room.join(alice);
        room.join(bob);
        room.join(carol);
        System.out.println("join alice, bob, carol -> members " + room.members());
        // The sender does not know who is listening; the room decides who receives it.
        System.out.println("alice.send(\"hi all\") -> delivered to " + alice.send("hi all"));
        bob.sendTo("alice", "psst");
        System.out.println("bob.sendTo(alice, \"psst\") -> alice received " + alice.received());
        System.out.println("carol received " + carol.received());
        room.leave(carol);
        System.out.println("carol leaves, bob.send(\"bye\") -> delivered to " + bob.send("bye")
                + ", members " + room.members());
        try {
            alice.sendTo("carol", "where are you?");
        } catch (MembershipException e) {
            System.out.println("alice.sendTo(carol) -> error: " + e.getMessage());
        }
        try {
            room.join(new User("bob", room));
        } catch (MembershipException e) {
            System.out.println("join a second bob -> error: " + e.getMessage());
        }
    }
}

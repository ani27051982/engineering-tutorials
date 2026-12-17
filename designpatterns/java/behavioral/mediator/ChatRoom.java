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
}

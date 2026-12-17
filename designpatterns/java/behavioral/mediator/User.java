package behavioral.mediator;

import java.util.ArrayList;
import java.util.List;

/**
 * A colleague of the Mediator pattern: a chat participant that only talks to its
 * {@link ChatMediator}. It holds no reference to any other user, so users can join and leave
 * without anyone else changing.
 *
 * @author Animesh Kumar Dubey
 */
public class User {

    private final String name;
    private final ChatMediator room;
    private final List<String> inbox = new ArrayList<>();

    /**
     * Creates a user bound to a room. Joining is a separate step ({@link ChatRoom#join(User)}).
     *
     * @param name display name, unique within a room
     * @param room the mediator
     */
    public User(String name, ChatMediator room) {
        this.name = name;
        this.room = room;
    }

    /**
     * The user's name.
     *
     * @return the name
     */
    public final String name() {
        return name;
    }

    /**
     * Broadcasts through the room.
     *
     * @param text message text
     * @return how many members received it
     * @throws MembershipException if this user is not a member
     */
    public int send(String text) {
        return room.broadcast(this, text);
    }

    /**
     * Sends to one member, named rather than referenced.
     *
     * @param recipientName the receiving member's name
     * @param text message text
     * @throws MembershipException if this user or the recipient is not a member
     * @throws IllegalArgumentException if the recipient is this user
     */
    public void sendTo(String recipientName, String text) {
        room.direct(this, recipientName, text);
    }

    /**
     * Called by the room to deliver a message. Not for other users.
     *
     * @param message the formatted message
     */
    public void receive(String message) {
        inbox.add(message);
    }

    /**
     * Every message delivered so far, oldest first.
     *
     * @return an immutable copy of the inbox
     */
    public List<String> received() {
        return List.copyOf(inbox);
    }
}

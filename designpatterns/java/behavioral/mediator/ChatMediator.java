package behavioral.mediator;

/**
 * What a {@link User} may ask of its room: the mediator interface of the
 * Mediator pattern.
 *
 * @author Animesh Kumar Dubey
 */
public interface ChatMediator {

    /**
     * Delivers {@code "<sender>: <text>"} to every other member.
     *
     * @param sender the member sending
     * @param text message text
     * @return how many members received it
     * @throws MembershipException if {@code sender} is not a member
     */
    int broadcast(User sender, String text);

    /**
     * Delivers {@code "<sender> (direct): <text>"} to one member, identified by name.
     *
     * @param sender the member sending
     * @param recipientName name of the receiving member
     * @param text message text
     * @throws MembershipException if the sender or the recipient is not a member
     * @throws IllegalArgumentException if the recipient is the sender
     */
    void direct(User sender, String recipientName, String text);
}

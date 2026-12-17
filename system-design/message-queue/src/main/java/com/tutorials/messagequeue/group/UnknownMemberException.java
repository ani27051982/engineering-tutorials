package com.tutorials.messagequeue.group;

/**
 * The member id is not in the group: it never joined, left, or was expired by
 * the session timeout.
 *
 * @author Animesh Kumar Dubey
 */
public final class UnknownMemberException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param groupId  the group
     * @param memberId the member that is not there
     */
    public UnknownMemberException(String groupId, String memberId) {
        super(memberId + " is not a member of " + groupId + " (join again)");
    }
}

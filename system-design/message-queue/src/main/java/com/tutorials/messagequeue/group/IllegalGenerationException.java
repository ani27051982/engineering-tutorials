package com.tutorials.messagequeue.group;

/**
 * A member quoted an old generation: the group rebalanced since it last asked, so the
 * partitions it thinks it owns may belong to someone else now. The member must fetch
 * its new assignment and resume from the committed offsets.
 *
 * @author Animesh Kumar Dubey
 */
public final class IllegalGenerationException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int currentGeneration;

    /**
     * Creates the exception.
     *
     * @param memberId          the member
     * @param given             generation it quoted
     * @param currentGeneration the group's generation now
     */
    public IllegalGenerationException(String memberId, int given, int currentGeneration) {
        super(memberId + " used generation " + given + " but the group is at " + currentGeneration
                + "; fetch the new assignment");
        this.currentGeneration = currentGeneration;
    }

    /** @return the group's generation now */
    public int currentGeneration() {
        return currentGeneration;
    }
}

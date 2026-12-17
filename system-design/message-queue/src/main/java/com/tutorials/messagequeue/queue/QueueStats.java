package com.tutorials.messagequeue.queue;

/**
 * Counters in the style of SQS's approximate queue attributes.
 *
 * @param visible  messages that a receive could return now
 * @param inFlight messages received and not yet deleted, still invisible
 * @param movedToDeadLetter messages this queue has moved to its dead letter queue
 *
 * @author Animesh Kumar Dubey
 */
public record QueueStats(int visible, int inFlight, int movedToDeadLetter) {
}

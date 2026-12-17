package com.tutorials.messagequeue.queue;

/**
 * A message handed to a consumer by {@link VisibilityQueue#receive}.
 *
 * @param messageId     stable id of the message
 * @param receiptHandle proof of this particular receive; needed to delete the message or
 *                      change its visibility, and replaced by every new receive
 * @param body          payload
 * @param receiveCount  how many times the message has been received, this time included
 * @param sentAt        epoch milliseconds when it was sent
 *
 * @author Animesh Kumar Dubey
 */
public record ReceivedMessage(String messageId, String receiptHandle, String body, int receiveCount, long sentAt) {
}

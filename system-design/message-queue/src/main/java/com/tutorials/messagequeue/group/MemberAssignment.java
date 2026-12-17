package com.tutorials.messagequeue.group;

import com.tutorials.messagequeue.log.TopicPartition;
import java.util.List;

/**
 * What a member learns when it joins or asks again after a rebalance.
 *
 * @param memberId   the member
 * @param generation the group generation the assignment belongs to; polls and commits
 *                   must quote it
 * @param partitions the partitions the member owns in this generation
 *
 * @author Animesh Kumar Dubey
 */
public record MemberAssignment(String memberId, int generation, List<TopicPartition> partitions) {
}

package com.tutorials.messagequeue.group;

import com.tutorials.messagequeue.log.TopicPartition;
import java.util.List;
import java.util.Map;

/**
 * Splits the partitions of the subscribed topics among the members of a group
 * (example 2). Every partition goes to exactly one member, so within a group each
 * record is processed by one consumer; a member may own several partitions, and a
 * member beyond the partition count owns none and sits idle.
 *
 * <p>Implementations must be deterministic: every member computes (or receives) the
 * same answer from the same sorted inputs.
 *
 * @author Animesh Kumar Dubey
 */
public interface Assignor {

    /** @return short name used in the API, for example {@code range} */
    String name();

    /**
     * Assigns partitions.
     *
     * @param members            member ids (any order; implementations sort them)
     * @param partitionsPerTopic topic name to its partition count
     * @return member id to its partitions, sorted; every member appears, possibly with none
     */
    Map<String, List<TopicPartition>> assign(List<String> members, Map<String, Integer> partitionsPerTopic);

    /**
     * Looks an assignor up by name.
     *
     * @param name {@code range} or {@code roundrobin}
     * @return the assignor
     */
    static Assignor named(String name) {
        return switch (name) {
            case "range" -> new RangeAssignor();
            case "roundrobin" -> new RoundRobinAssignor();
            default -> throw new IllegalArgumentException("unknown assignor " + name + " (range or roundrobin)");
        };
    }
}

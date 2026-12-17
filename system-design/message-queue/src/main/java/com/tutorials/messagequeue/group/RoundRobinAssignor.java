package com.tutorials.messagequeue.group;

import com.tutorials.messagequeue.log.TopicPartition;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Kafka's round-robin strategy: lay out every partition of every topic in sorted
 * order and deal them to the sorted members like cards.
 *
 * <p>Counts never differ by more than one across all topics together, but the
 * partitions of one topic land on different members than with range, and a single
 * join or leave can move almost every partition.
 *
 * @author Animesh Kumar Dubey
 */
public final class RoundRobinAssignor implements Assignor {

    @Override
    public String name() {
        return "roundrobin";
    }

    @Override
    public Map<String, List<TopicPartition>> assign(List<String> members, Map<String, Integer> partitionsPerTopic) {
        List<String> sorted = members.stream().sorted().toList();
        Map<String, List<TopicPartition>> out = new TreeMap<>();
        sorted.forEach(m -> out.put(m, new ArrayList<>()));
        if (sorted.isEmpty()) {
            return out;
        }
        int next = 0;
        for (Map.Entry<String, Integer> topic : new TreeMap<>(partitionsPerTopic).entrySet()) {
            for (int p = 0; p < topic.getValue(); p++) {
                out.get(sorted.get(next % sorted.size())).add(new TopicPartition(topic.getKey(), p));
                next++;
            }
        }
        return out;
    }
}

package com.tutorials.messagequeue.group;

import com.tutorials.messagequeue.log.TopicPartition;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Kafka's range strategy: per topic, members (sorted) get consecutive blocks of
 * partitions; the first {@code partitions % members} members get one extra.
 *
 * <p>Same-numbered partitions of different topics go to the same member, which is
 * handy for joining two co-partitioned topics. The cost: the extras always go to the
 * same first members, so with several topics the imbalance adds up (2 members and two
 * 3-partition topics give 4 + 2).
 *
 * @author Animesh Kumar Dubey
 */
public final class RangeAssignor implements Assignor {

    @Override
    public String name() {
        return "range";
    }

    @Override
    public Map<String, List<TopicPartition>> assign(List<String> members, Map<String, Integer> partitionsPerTopic) {
        List<String> sorted = members.stream().sorted().toList();
        Map<String, List<TopicPartition>> out = new TreeMap<>();
        sorted.forEach(m -> out.put(m, new ArrayList<>()));
        if (sorted.isEmpty()) {
            return out;
        }
        for (Map.Entry<String, Integer> topic : new TreeMap<>(partitionsPerTopic).entrySet()) {
            int partitions = topic.getValue();
            int each = partitions / sorted.size();
            int extra = partitions % sorted.size();
            for (int i = 0; i < sorted.size(); i++) {
                int start = i * each + Math.min(i, extra);
                int count = each + (i < extra ? 1 : 0);
                for (int p = start; p < start + count; p++) {
                    out.get(sorted.get(i)).add(new TopicPartition(topic.getKey(), p));
                }
            }
        }
        return out;
    }
}

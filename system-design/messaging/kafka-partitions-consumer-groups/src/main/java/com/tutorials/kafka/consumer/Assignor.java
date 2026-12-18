package com.tutorials.kafka.consumer;

import com.tutorials.kafka.core.TopicPartition;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Splits a topic's partitions among the members of a group. Every implementation is
 * deterministic: the same members, partitions and current ownership give the same answer.
 *
 * @author Animesh Kumar Dubey
 */
public interface Assignor {

    /**
     * @param members    member ids
     * @param partitions every partition of the subscribed topic
     * @param owned      what each member owns now (used only by sticky assignors)
     * @return member id to its partitions, sorted; every member has an entry
     */
    Map<String, List<TopicPartition>> assign(List<String> members, List<TopicPartition> partitions,
                                             Map<String, List<TopicPartition>> owned);

    /** @return the assignor's name as Kafka spells it */
    String name();

    /**
     * @param name {@code range}, {@code roundrobin} or {@code cooperative-sticky}
     * @return the assignor
     */
    static Assignor named(String name) {
        return switch (name.toLowerCase(Locale.ROOT)) {
            case "range" -> new Range();
            case "roundrobin", "round-robin" -> new RoundRobin();
            case "cooperative-sticky", "sticky" -> new CooperativeSticky();
            default -> throw new IllegalArgumentException("assignor must be range, roundrobin or cooperative-sticky");
        };
    }

    private static Map<String, List<TopicPartition>> empty(List<String> members) {
        Map<String, List<TopicPartition>> out = new TreeMap<>();
        for (String m : members) {
            out.put(m, new ArrayList<>());
        }
        return out;
    }

    /**
     * Range: members in name order each take a contiguous block; the first
     * {@code partitions % members} take one extra. With several topics the same members get
     * the extra partition of every topic, which is why range can be lopsided.
     */
    final class Range implements Assignor {
        @Override
        public Map<String, List<TopicPartition>> assign(List<String> members, List<TopicPartition> partitions,
                                                        Map<String, List<TopicPartition>> owned) {
            List<String> ms = members.stream().sorted().toList();
            Map<String, List<TopicPartition>> out = empty(ms);
            Map<String, List<TopicPartition>> byTopic = new TreeMap<>();
            for (TopicPartition tp : partitions) {
                byTopic.computeIfAbsent(tp.topic(), k -> new ArrayList<>()).add(tp);
            }
            for (List<TopicPartition> tps : byTopic.values()) {
                tps.sort(Comparator.naturalOrder());
                int per = tps.size() / ms.size();
                int extra = tps.size() % ms.size();
                int i = 0;
                for (int m = 0; m < ms.size(); m++) {
                    int n = per + (m < extra ? 1 : 0);
                    for (int k = 0; k < n; k++) {
                        out.get(ms.get(m)).add(tps.get(i++));
                    }
                }
            }
            return out;
        }

        @Override
        public String name() {
            return "range";
        }
    }

    /** Round robin: partitions in order dealt one at a time to members in name order. */
    final class RoundRobin implements Assignor {
        @Override
        public Map<String, List<TopicPartition>> assign(List<String> members, List<TopicPartition> partitions,
                                                        Map<String, List<TopicPartition>> owned) {
            List<String> ms = members.stream().sorted().toList();
            Map<String, List<TopicPartition>> out = empty(ms);
            List<TopicPartition> tps = new ArrayList<>(partitions);
            tps.sort(Comparator.naturalOrder());
            for (int i = 0; i < tps.size(); i++) {
                out.get(ms.get(i % ms.size())).add(tps.get(i));
            }
            return out;
        }

        @Override
        public String name() {
            return "roundrobin";
        }
    }

    /**
     * Cooperative sticky: as balanced as round robin (every member gets the floor or the
     * ceiling of partitions / members), but each member keeps as many of the partitions it
     * owns as its quota allows, so a membership change moves as few partitions as possible.
     * The members owning the most get the ceiling quotas.
     */
    final class CooperativeSticky implements Assignor {
        @Override
        public Map<String, List<TopicPartition>> assign(List<String> members, List<TopicPartition> partitions,
                                                        Map<String, List<TopicPartition>> owned) {
            List<String> ms = members.stream().sorted().toList();
            Map<String, List<TopicPartition>> out = empty(ms);
            Set<TopicPartition> exists = new HashSet<>(partitions);
            Set<TopicPartition> claimed = new HashSet<>();
            Map<String, List<TopicPartition>> valid = new HashMap<>();
            for (String m : ms) {
                List<TopicPartition> mine = new ArrayList<>();
                for (TopicPartition tp : owned.getOrDefault(m, List.of()).stream().sorted().toList()) {
                    if (exists.contains(tp) && claimed.add(tp)) {
                        mine.add(tp);
                    }
                }
                valid.put(m, mine);
            }
            List<String> byOwned = new ArrayList<>(ms);
            byOwned.sort(Comparator.comparingInt((String m) -> -valid.get(m).size()).thenComparing(m -> m));
            int floor = partitions.size() / ms.size();
            int ceilings = partitions.size() % ms.size();
            Map<String, Integer> quota = new HashMap<>();
            for (int i = 0; i < byOwned.size(); i++) {
                quota.put(byOwned.get(i), floor + (i < ceilings ? 1 : 0));
            }
            Set<TopicPartition> taken = new HashSet<>();
            for (String m : ms) {
                for (TopicPartition tp : valid.get(m)) {
                    if (out.get(m).size() < quota.get(m)) {
                        out.get(m).add(tp);
                        taken.add(tp);
                    }
                }
            }
            List<TopicPartition> free = new ArrayList<>();
            for (TopicPartition tp : partitions.stream().sorted().toList()) {
                if (!taken.contains(tp)) {
                    free.add(tp);
                }
            }
            int next = 0;
            for (TopicPartition tp : free) {
                for (int tries = 0; tries < ms.size(); tries++) {
                    String m = ms.get((next + tries) % ms.size());
                    if (out.get(m).size() < quota.get(m)) {
                        out.get(m).add(tp);
                        next = (next + tries + 1) % ms.size();
                        break;
                    }
                }
            }
            for (List<TopicPartition> l : out.values()) {
                l.sort(Comparator.naturalOrder());
            }
            return out;
        }

        @Override
        public String name() {
            return "cooperative-sticky";
        }
    }
}

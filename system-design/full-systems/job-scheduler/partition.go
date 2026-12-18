// Partitioning: jobs are split into a fixed number of partitions by a hash
// of the job id, and each partition has exactly one owner among the live
// scheduler nodes, chosen by rendezvous (highest random weight) hashing.
// Ownership is enforced with a lease per partition (store.go); rendezvous
// only says who should try to hold it, so adding or removing a node moves
// only the partitions that node gains or loses (about P/N of them).
//
// Author: Animesh Kumar Dubey

package scheduler

import (
	"sort"
	"strconv"
)

// PartitionOf maps a job id to a partition. Keyed by job id, not tenant, so
// one tenant with a million jobs spreads over every partition.
func PartitionOf(jobID string, partitions int) int {
	if partitions <= 1 {
		return 0
	}
	return int(hash64("job", jobID) % uint64(partitions))
}

// PartitionOfTenant is the alternative this lesson argues against: every
// job of a tenant in one partition (one scheduler node does all its work).
func PartitionOfTenant(tenant string, partitions int) int {
	if partitions <= 1 {
		return 0
	}
	return int(hash64("tenant", tenant) % uint64(partitions))
}

// PreferredOwner picks the node that should own a partition: the node with
// the highest hash of (node, partition). Every node computes the same answer
// from the same membership list, without talking to the others.
func PreferredOwner(partition int, nodes []string) string {
	best, bestScore := "", uint64(0)
	p := strconv.Itoa(partition)
	for _, n := range nodes {
		if s := hash64(n, p); best == "" || s > bestScore || (s == bestScore && n < best) {
			best, bestScore = n, s
		}
	}
	return best
}

// Assignment returns the preferred owner of every partition.
func Assignment(partitions int, nodes []string) map[string][]int {
	sorted := append([]string(nil), nodes...)
	sort.Strings(sorted)
	out := map[string][]int{}
	for p := 0; p < partitions; p++ {
		o := PreferredOwner(p, sorted)
		out[o] = append(out[o], p)
	}
	return out
}

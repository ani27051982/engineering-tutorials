// Message is what flows through the pipeline: an event from a tenant with a
// key. The key picks the partition, and the sequence number per partition
// lets the sink notice reordering.
//
// Author: Animesh Kumar Dubey

package backpressure

import (
	"hash/fnv"
	"time"
)

// Message is one event in the pipeline.
type Message struct {
	ID        uint64    `json:"id"`
	Tenant    string    `json:"tenant"`
	Key       string    `json:"key"`
	Partition int       `json:"partition"`
	Seq       uint64    `json:"seq"` // per partition, in creation order
	Created   time.Time `json:"created"`
	Attempt   int       `json:"attempt,omitempty"` // 0 for the first send, 1 for the first retry...
	Payload   string    `json:"payload,omitempty"`
	Enriched  string    `json:"enriched,omitempty"`
	RequestID string    `json:"request_id,omitempty"`
}

// MessageBytes is the in-memory size the lesson assumes for one message
// (payload, headers and bookkeeping). Peak memory is counted in these units.
const MessageBytes = 1024

// PartitionFor maps a key to one of n partitions with FNV-1a, the same
// idea as Kafka's default partitioner (which uses murmur2): the same key
// always lands on the same partition, so per-key order can be kept.
func PartitionFor(key string, n int) int {
	if n <= 1 {
		return 0
	}
	h := fnv.New32a()
	_, _ = h.Write([]byte(key))
	return int(h.Sum32() % uint32(n))
}

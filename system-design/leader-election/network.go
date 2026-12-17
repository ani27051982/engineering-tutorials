// Simulated discrete-time network between numbered nodes with seeded random
// delays, message drops and partitions.
//
// Author: Animesh Kumar Dubey

package election

import (
	"math/rand/v2"
	"sort"
)

// Envelope is a message in flight on the simulated network.
type Envelope struct {
	From, To  int
	Payload   any
	DeliverAt int // tick at which it arrives
	seq       int // send order, to break ties deterministically
}

// NetConfig configures the simulated network.
type NetConfig struct {
	// MinDelay and MaxDelay bound the delivery delay in ticks (inclusive).
	// MinDelay below 1 becomes 1: nothing arrives in the tick it was sent.
	MinDelay, MaxDelay int
	// DropPermille is the chance, in thousandths, that a message is lost.
	DropPermille int
}

// NetStats counts what happened to messages.
type NetStats struct {
	Sent      int `json:"sent"`
	Delivered int `json:"delivered"`
	Dropped   int `json:"dropped"`
	// Blocked counts messages that could not cross a partition, whether
	// it existed when they were sent or appeared while they were in flight.
	Blocked int `json:"blocked"`
}

// Network is an in-process, discrete-time network between numbered nodes.
// It delays every message by a random number of ticks, drops some at
// random, and can be split into partitions whose members cannot reach
// each other. All randomness comes from one seeded generator, so a given
// seed always loses the same messages.
//
// Network is not safe for concurrent use; the Cluster that owns it holds
// the lock.
type Network struct {
	cfg      NetConfig
	rng      *rand.Rand
	inflight []Envelope
	seq      int
	group    map[int]int // node -> partition group; absent = group 0
	stats    NetStats
}

// NewNetwork creates a network with its own seeded random source.
func NewNetwork(cfg NetConfig, rng *rand.Rand) *Network {
	if cfg.MinDelay < 1 {
		cfg.MinDelay = 1
	}
	if cfg.MaxDelay < cfg.MinDelay {
		cfg.MaxDelay = cfg.MinDelay
	}
	return &Network{cfg: cfg, rng: rng, group: map[int]int{}}
}

// Partition splits the network: nodes in different groups cannot talk.
// Nodes not listed in any group form one more group together. Messages
// already in flight across the new split are lost on arrival.
func (n *Network) Partition(groups ...[]int) {
	n.group = map[int]int{}
	for i, g := range groups {
		for _, id := range g {
			n.group[id] = i + 1
		}
	}
}

// Heal removes every partition.
func (n *Network) Heal() { n.group = map[int]int{} }

// Connected reports whether a and b can currently exchange messages.
func (n *Network) Connected(a, b int) bool { return n.group[a] == n.group[b] }

// SetDropPermille changes the random loss rate.
func (n *Network) SetDropPermille(p int) { n.cfg.DropPermille = p }

// Stats returns the message counters.
func (n *Network) Stats() NetStats { return n.stats }

// Send queues payload from one node to another at tick now.
func (n *Network) Send(from, to int, payload any, now int) {
	n.stats.Sent++
	if !n.Connected(from, to) {
		n.stats.Blocked++
		return
	}
	// Draw the drop decision and the delay for every message, even dropped
	// ones, so that changing the drop rate does not reshuffle the delays
	// of unrelated messages.
	drop := n.rng.IntN(1000) < n.cfg.DropPermille
	delay := n.cfg.MinDelay + n.rng.IntN(n.cfg.MaxDelay-n.cfg.MinDelay+1)
	if drop {
		n.stats.Dropped++
		return
	}
	n.seq++
	n.inflight = append(n.inflight, Envelope{From: from, To: to, Payload: payload, DeliverAt: now + delay, seq: n.seq})
}

// Deliver removes and returns every message due at or before now, in
// arrival order (ties in send order). Messages whose endpoints are
// partitioned at delivery time are dropped.
func (n *Network) Deliver(now int) []Envelope {
	var due, later []Envelope
	for _, e := range n.inflight {
		if e.DeliverAt <= now {
			due = append(due, e)
		} else {
			later = append(later, e)
		}
	}
	n.inflight = later
	sort.Slice(due, func(i, j int) bool {
		if due[i].DeliverAt != due[j].DeliverAt {
			return due[i].DeliverAt < due[j].DeliverAt
		}
		return due[i].seq < due[j].seq
	})
	out := due[:0]
	for _, e := range due {
		if !n.Connected(e.From, e.To) {
			n.stats.Blocked++
			continue
		}
		n.stats.Delivered++
		out = append(out, e)
	}
	return out
}

// InFlight returns the number of queued messages.
func (n *Network) InFlight() int { return len(n.inflight) }

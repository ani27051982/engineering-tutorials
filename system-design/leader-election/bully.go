// Package election is a teaching implementation of leader election.
//
// Three designs, from simplest to most used in production:
//
//   - Bully (bully.go): the highest-numbered live node wins. Simple, but
//     it assumes reliable failure detection and has no notion of a stale
//     leader, so a network partition yields two leaders.
//   - Raft-style election (raft.go) over a simulated network (network.go)
//     with partitions and message drops: terms, RequestVote, one vote per
//     term, randomized timeouts and "higher term wins". At most one leader
//     per term, and only a side with a majority can elect one.
//   - Leases on a lock service with fencing tokens (lease.go): how most
//     applications elect a leader in practice (ZooKeeper, etcd, Consul,
//     Chubby), and why a paused old leader must be fenced at the storage it
//     writes to.
//
// StatusHandler (status.go) serves any node's view as JSON over HTTP.
//
// Every source of nondeterminism is injected: simulated time is a tick
// counter, randomness comes from seeded generators, and the lease clock is
// a Clock. The same seed always produces the same election.
//
// Author: Animesh Kumar Dubey
package election

import "sort"

// BullyKind is the type of a bully-algorithm message.
type BullyKind string

const (
	// Election: "I am starting an election; anyone higher, answer."
	Election BullyKind = "ELECTION"
	// Answer: "I am alive and higher than you; I take over from here."
	Answer BullyKind = "ANSWER"
	// Coordinator: "I am the new leader."
	Coordinator BullyKind = "COORDINATOR"
)

// BullyMessage is one message sent during a bully election.
type BullyMessage struct {
	From int       `json:"from"`
	To   int       `json:"to"`
	Kind BullyKind `json:"kind"`
	// Delivered is false when the receiver is down. The sender only finds
	// out by waiting for a timeout, which is what makes bully slow when
	// the highest nodes are dead.
	Delivered bool `json:"delivered"`
}

// BullyResult is the outcome of one election.
type BullyResult struct {
	Leader   int            `json:"leader"`
	Messages []BullyMessage `json:"messages"`
	// Timeouts counts elections that ended by waiting for answers that
	// never came. The winner always waits one; every lost message to a
	// dead node is also part of some wait.
	Timeouts int `json:"timeouts"`
}

// Bully simulates the bully algorithm (Garcia-Molina, 1982) over nodes
// with integer IDs, delivering messages instantly and in a fixed order so
// the result is deterministic.
//
// A node that notices the leader is gone sends ELECTION to every node with
// a higher ID. Any live higher node answers and starts its own election.
// A node that hears no answer before its timeout declares itself leader
// and sends COORDINATOR to everyone. The highest live ID always wins.
//
// The weakness this lesson is about: "no answer" is the failure detector.
// If the network splits, each side sees the other as dead and each elects
// its own leader. Nothing like a term number lets the two compare notes.
type Bully struct {
	ids    []int
	alive  map[int]bool
	leader int
}

// NewBully creates a cluster with the given IDs, all alive and with the
// highest ID as leader.
func NewBully(ids ...int) *Bully {
	b := &Bully{alive: map[int]bool{}}
	for _, id := range ids {
		if !b.alive[id] {
			b.ids = append(b.ids, id)
		}
		b.alive[id] = true
	}
	sort.Ints(b.ids)
	if len(b.ids) > 0 {
		b.leader = b.ids[len(b.ids)-1]
	}
	return b
}

// Leader returns the current leader (0 if none was ever elected).
func (b *Bully) Leader() int { return b.leader }

// Alive reports whether id is up.
func (b *Bully) Alive(id int) bool { return b.alive[id] }

// Fail marks id as crashed.
func (b *Bully) Fail(id int) { b.alive[id] = false }

// Recover brings id back. A recovering node immediately starts an
// election; if it has the highest ID it "bullies" its way back to
// leadership, which is where the algorithm got its name.
func (b *Bully) Recover(id int) BullyResult {
	b.alive[id] = true
	return b.Elect(id)
}

// Elect runs an election started by starter, which must be alive. If it
// is not, the result has Leader 0 and no messages.
func (b *Bully) Elect(starter int) BullyResult {
	var res BullyResult
	if !b.alive[starter] {
		return res
	}
	queue := []int{starter}
	started := map[int]bool{starter: true}
	for len(queue) > 0 {
		p := queue[0]
		queue = queue[1:]
		answered := false
		for _, q := range b.ids {
			if q <= p {
				continue
			}
			res.Messages = append(res.Messages, BullyMessage{p, q, Election, b.alive[q]})
			if !b.alive[q] {
				continue
			}
			res.Messages = append(res.Messages, BullyMessage{q, p, Answer, true})
			answered = true
			if !started[q] {
				started[q] = true
				queue = append(queue, q)
			}
		}
		if answered {
			continue // someone higher took over; p waits for COORDINATOR
		}
		// No answer before the timeout: p is the highest live node.
		res.Timeouts++
		res.Leader = p
		for _, q := range b.ids {
			if q != p {
				res.Messages = append(res.Messages, BullyMessage{p, q, Coordinator, b.alive[q]})
			}
		}
	}
	b.leader = res.Leader
	return res
}

// ElectWithin runs a bully election that can only see the nodes in group,
// as happens on one side of a network partition: nodes outside the group
// look dead. It does not change the cluster's recorded leader, so two
// calls show what each side of a split concludes.
func (b *Bully) ElectWithin(starter int, group []int) BullyResult {
	in := map[int]bool{}
	for _, id := range group {
		in[id] = true
	}
	view := &Bully{ids: b.ids, alive: map[int]bool{}}
	for _, id := range b.ids {
		view.alive[id] = b.alive[id] && in[id]
	}
	return view.Elect(starter)
}

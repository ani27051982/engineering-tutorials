// Snapshots and log compaction: each node replaces its applied log prefix
// with a copy of the state machine, and a leader sends that snapshot to a
// follower that is too far behind for the entries it still has.
//
// Author: Animesh Kumar Dubey

package election

import "fmt"

// Snapshot is the state machine at log index Index, plus what is needed
// to carry on from there: the term of that entry (for the consistency
// check), the configuration in force, and the client sessions (so
// duplicate detection survives compaction).
//
// A Snapshot is never changed after it is made, so the leader can put the
// same value in many messages.
type Snapshot struct {
	Index    int                `json:"index"`
	Term     int                `json:"term"`
	Members  []int              `json:"members"`
	Data     map[string]string  `json:"data"`
	Sessions map[string]Session `json:"sessions"`
}

// restore builds a state machine from the snapshot that keeps sessions for
// window entries.
func (s Snapshot) restore(window int) *KV {
	return &KV{data: copyStrings(s.Data), sessions: copySessions(s.Sessions), applied: s.Index, window: window}
}

// InstallSnapshot carries a whole snapshot to a follower whose next entry
// the leader has already compacted away. Real systems stream it in chunks;
// here it is one message.
type InstallSnapshot struct {
	Term, Leader int
	Snap         Snapshot
	SentAt       int
}

// maybeSnapshot compacts n's log once SnapshotEvery applied entries have
// built up since the last snapshot.
func (c *Cluster) maybeSnapshot(n *raftNode) {
	if n.cfg.SnapshotEvery > 0 && n.lastApplied-n.log.snapIndex >= n.cfg.SnapshotEvery {
		c.takeSnapshot(n)
	}
}

func (c *Cluster) takeSnapshot(n *raftNode) {
	i := n.lastApplied
	t, _ := n.log.term(i)
	n.snapshot = Snapshot{Index: i, Term: t, Members: n.configAt(i),
		Data: copyStrings(n.kv.data), Sessions: copySessions(n.kv.sessions)}
	dropped := i - n.log.snapIndex
	n.log.compactTo(i)
	n.stats.snapshotsTaken++
	c.record(n.id, "snapshot", n.term, fmt.Sprintf("at index %d, dropped %d entries, %d keys", i, dropped, len(n.snapshot.Data)))
}

// Snapshot makes node id take a snapshot now (normally SnapshotEvery
// decides). It returns the snapshot's index.
func (c *Cluster) Snapshot(id int) int {
	c.mu.Lock()
	defer c.mu.Unlock()
	n, ok := c.nodes[id]
	if !ok || n.lastApplied == n.log.snapIndex {
		return 0
	}
	c.takeSnapshot(n)
	return n.log.snapIndex
}

// handleInstallSnapshot runs on a follower once the term checks passed.
func (c *Cluster) handleInstallSnapshot(n *raftNode, m InstallSnapshot) AppendEntriesReply {
	s := m.Snap
	r := AppendEntriesReply{Term: n.term, From: n.id, SentAt: m.SentAt, Success: true, MatchIndex: s.Index}
	if s.Index <= n.commitIndex {
		return r // we already have everything it holds
	}
	if t, ok := n.log.term(s.Index); ok && t == s.Term {
		n.log.compactTo(s.Index) // our log continues it: keep the suffix
	} else {
		n.log.reset(s.Index, s.Term)
	}
	n.snapshot = s
	n.kv = s.restore(n.kv.window)
	n.commitIndex, n.lastApplied = s.Index, s.Index
	n.members = n.configAt(n.log.lastIndex())
	// Proposals this node made as an earlier leader that the snapshot now
	// covers. Their entries are gone, so only the client's session can say
	// whether a write took effect; without one the outcome is unknown.
	for i, p := range n.pending {
		if i <= s.Index {
			delete(n.pending, i)
			if ses, ok := s.Sessions[p.Cmd.Client]; ok && ses.Seq == p.Cmd.Seq && ses.Sum == p.Cmd.sum() {
				c.finish(n, p, nil)
			} else {
				c.finish(n, p, ErrOutcomeUnknown)
			}
		}
	}
	c.dropLostProposals(n)
	c.record(n.id, "install-snapshot", n.term, fmt.Sprintf("index %d from %d", s.Index, m.Leader))
	return r
}

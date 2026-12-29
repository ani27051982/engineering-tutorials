// Raft log replication on top of the election in raft.go: the log with a
// snapshot offset, Propose, AppendEntries with the consistency check and
// log repair, commit by majority and applying entries to the key-value
// state machine.
//
// Author: Animesh Kumar Dubey

package election

import (
	"errors"
	"fmt"
	"sort"
)

// Command is what a log entry asks the state machine to do.
type Command struct {
	// Kind is "put", "delete", "noop" (a new leader's first entry) or
	// "config" (a membership change, see membership.go).
	Kind  string `json:"kind"`
	Key   string `json:"key,omitempty"`
	Value string `json:"value,omitempty"`
	// Client and Seq make a write idempotent: the state machine applies
	// (Client, Seq) at most once, so a client that retries after a timeout
	// cannot apply its write twice. Seq starts at 1 and grows with every new
	// write, and a client sends one write at a time (see KV).
	Client  string `json:"client,omitempty"`
	Seq     uint64 `json:"seq,omitempty"`
	Members []int  `json:"members,omitempty"`
}

// Entry is one slot of the replicated log.
type Entry struct {
	Index int     `json:"index"`
	Term  int     `json:"term"`
	Cmd   Command `json:"cmd"`
}

var (
	// ErrLost: a newer leader's entry committed in the place of the
	// proposal's entry, so the proposal never committed and never will. The
	// client may retry (with the same Client and Seq).
	ErrLost = errors.New("election: entry overwritten by a newer leader, not committed")
	// ErrOutcomeUnknown: the node lost track of the entry (a snapshot
	// replaced that part of its log), so it may have committed or not. Only
	// a retry with the same Client and Seq is safe.
	ErrOutcomeUnknown = errors.New("election: outcome unknown, the entry may or may not have committed")
	// ErrNoSeq: a write named a Client but no Seq, so it could not be told
	// from a repeat.
	ErrNoSeq = errors.New("election: a write with a client id needs a sequence number of 1 or more")
	// ErrStaleSeq: the client's newer write was applied before this one, so
	// this one was not applied. It is a very late repeat, or the client had
	// two writes under way at once.
	ErrStaleSeq = errors.New("election: a newer write of this client was already applied, this one was not")
	// ErrSeqReused: the client's last applied write had the same Seq but
	// other contents. This one was not applied.
	ErrSeqReused = errors.New("election: sequence number already used for a different write")
	// ErrNodeDown: the node is crashed.
	ErrNodeDown = errors.New("election: node is down")
	// ErrNotReady: the leader has not committed an entry of its own term
	// yet, so it does not know the true commit index.
	ErrNotReady = errors.New("election: leader has not committed an entry in its term yet")
	// ErrTransferring: the leader is handing leadership to another node.
	ErrTransferring = errors.New("election: leadership transfer in progress")
)

// NotLeaderError is returned when a write or a leader read reaches a node
// that does not lead. Leader is its best guess (0 if it has none).
type NotLeaderError struct{ Leader int }

func (e NotLeaderError) Error() string {
	if e.Leader == 0 {
		return "election: not the leader, and no leader is known"
	}
	return fmt.Sprintf("election: not the leader (try node %d)", e.Leader)
}

// IsNotLeader reports whether err is a NotLeaderError and returns its hint.
func IsNotLeader(err error) (leader int, ok bool) {
	var nl NotLeaderError
	if errors.As(err, &nl) {
		return nl.Leader, true
	}
	return 0, false
}

// raftLog is the log after the last snapshot: entries[i] has index
// snapIndex+1+i. Everything up to snapIndex lives in the snapshot.
type raftLog struct {
	snapIndex, snapTerm int
	entries             []Entry
}

func (l *raftLog) lastIndex() int { return l.snapIndex + len(l.entries) }

func (l *raftLog) lastTerm() int {
	if len(l.entries) == 0 {
		return l.snapTerm
	}
	return l.entries[len(l.entries)-1].Term
}

// term returns the term of entry i, if the log still knows it.
func (l *raftLog) term(i int) (int, bool) {
	if i == l.snapIndex {
		return l.snapTerm, true
	}
	if i < l.snapIndex || i > l.lastIndex() {
		return 0, false
	}
	return l.entries[i-l.snapIndex-1].Term, true
}

func (l *raftLog) entry(i int) Entry { return l.entries[i-l.snapIndex-1] }

// from copies up to max entries starting at index i.
func (l *raftLog) from(i, max int) []Entry {
	if i > l.lastIndex() {
		return nil
	}
	end := min(l.lastIndex(), i+max-1)
	return append([]Entry(nil), l.entries[i-l.snapIndex-1:end-l.snapIndex]...)
}

// truncateFrom drops entries with index >= i.
func (l *raftLog) truncateFrom(i int) { l.entries = l.entries[:i-l.snapIndex-1] }

func (l *raftLog) append(es ...Entry) { l.entries = append(l.entries, es...) }

// compactTo drops entries up to and including i (which must be in the log).
func (l *raftLog) compactTo(i int) {
	t, _ := l.term(i)
	l.entries = append([]Entry(nil), l.entries[i-l.snapIndex:]...)
	l.snapIndex, l.snapTerm = i, t
}

// reset empties the log and starts it after a snapshot at (i, t).
func (l *raftLog) reset(i, t int) {
	l.entries = nil
	l.snapIndex, l.snapTerm = i, t
}

// configAt returns the configuration in force at index i: the latest
// config entry at or before i, else the snapshot's. Raft uses the latest
// configuration in the log, committed or not.
func (n *raftNode) configAt(i int) []int {
	for j := min(i, n.log.lastIndex()); j > n.log.snapIndex; j-- {
		if e := n.log.entry(j); e.Cmd.Kind == "config" {
			return append([]int(nil), e.Cmd.Members...)
		}
	}
	return append([]int(nil), n.snapshot.Members...)
}

// configIndex returns the index of the latest config entry in the log, or
// the snapshot index if there is none after it.
func (n *raftNode) configIndex() int {
	for j := n.log.lastIndex(); j > n.log.snapIndex; j-- {
		if n.log.entry(j).Cmd.Kind == "config" {
			return j
		}
	}
	return n.log.snapIndex
}

// committedInTerm reports whether the leader has committed an entry of its
// own term, the point from which its commitIndex is known to be current.
func (n *raftNode) committedInTerm() bool {
	t, ok := n.log.term(n.commitIndex)
	return ok && t == n.term
}

func (n *raftNode) maxEntries() int {
	if n.cfg.MaxEntriesPerMessage > 0 {
		return n.cfg.MaxEntriesPerMessage
	}
	return 64
}

// Proposal tracks one write from Propose until it commits or is lost.
type Proposal struct {
	c          *Cluster
	Node       int     `json:"node"`
	Index      int     `json:"index"`
	Term       int     `json:"term"`
	Cmd        Command `json:"cmd"`
	ProposedAt int     `json:"proposed_at"`
	done       bool
	duplicate  bool
	err        error
	doneAt     int
}

// Result reports whether the proposal is finished and, if so, how: nil
// means committed and applied on the proposing node.
func (p *Proposal) Result() (done bool, err error) {
	p.c.mu.Lock()
	defer p.c.mu.Unlock()
	return p.done, p.err
}

// DoneAt is the tick at which the proposal finished (0 if it has not).
func (p *Proposal) DoneAt() int {
	p.c.mu.Lock()
	defer p.c.mu.Unlock()
	return p.doneAt
}

// Duplicate reports whether the state machine had already applied the same
// (Client, Seq), so this entry changed nothing.
func (p *Proposal) Duplicate() bool {
	p.c.mu.Lock()
	defer p.c.mu.Unlock()
	return p.duplicate
}

func (c *Cluster) finish(n *raftNode, p *Proposal, err error) {
	if p.done {
		return
	}
	p.done, p.err, p.doneAt = true, err, c.now
	if err == nil {
		n.stats.commitLatency.Observe(float64(c.now - p.ProposedAt))
	}
}

// Propose appends a command to the log of node id, which must be the
// leader. The returned Proposal finishes when the entry is applied on
// that node (committed), when another entry committed in its place
// (ErrLost), or when the node can no longer tell (ErrOutcomeUnknown).
func (c *Cluster) Propose(id int, cmd Command) (*Proposal, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	n, err := c.leaderNode(id)
	if err != nil {
		return nil, err
	}
	if cmd.Kind == "config" {
		return nil, errors.New("election: use AddServer or RemoveServer to change membership")
	}
	if cmd.Kind != "put" && cmd.Kind != "delete" && cmd.Kind != "noop" {
		return nil, fmt.Errorf("election: unknown command kind %q", cmd.Kind)
	}
	if cmd.Client != "" && cmd.Seq == 0 {
		return nil, ErrNoSeq
	}
	if n.transferTo != 0 {
		return nil, ErrTransferring
	}
	return c.appendLocal(n, cmd), nil
}

// leaderNode returns node id if it is up and believes it leads.
func (c *Cluster) leaderNode(id int) (*raftNode, error) {
	n, ok := c.nodes[id]
	if !ok {
		return nil, fmt.Errorf("election: no node %d", id)
	}
	if !n.up {
		return nil, ErrNodeDown
	}
	if n.role != Leader {
		return nil, NotLeaderError{Leader: n.leader}
	}
	return n, nil
}

// appendLocal appends a command of the leader's term to its own log.
func (c *Cluster) appendLocal(n *raftNode, cmd Command) *Proposal {
	e := Entry{Index: n.log.lastIndex() + 1, Term: n.term, Cmd: cmd}
	p := &Proposal{c: c, Node: n.id, Index: e.Index, Term: e.Term, Cmd: cmd, ProposedAt: c.now}
	if old := n.pending[e.Index]; old != nil {
		// Left from an earlier leadership of this node, whose entry here was
		// cut off its log but may still be on another node's.
		c.finish(n, old, ErrOutcomeUnknown)
	}
	n.pending[e.Index] = p
	c.appendEntries(n, []Entry{e})
	n.dirty = true
	c.advanceCommit(n) // a one-node cluster commits at once
	return p
}

// appendEntries adds entries to n's log; a config entry takes effect as
// soon as it is in the log.
func (c *Cluster) appendEntries(n *raftNode, es []Entry) {
	n.log.append(es...)
	for _, e := range es {
		if e.Cmd.Kind == "config" {
			n.members = append([]int(nil), e.Cmd.Members...)
			if n.role == Leader {
				for _, p := range n.peers() {
					if _, ok := n.nextIndex[p]; !ok {
						n.nextIndex[p] = n.log.lastIndex() + 1
					}
				}
			}
		}
	}
}

// replicate sends new entries to every peer that has not been sent them.
func (c *Cluster) replicate(n *raftNode) {
	for _, p := range n.peers() {
		if next, ok := n.nextIndex[p]; !ok || next <= n.log.lastIndex() {
			c.sendAppend(n, p)
		}
	}
	n.dirty = false
}

// sendAppend sends peer p everything from its nextIndex (at most one
// message's worth), or the snapshot if those entries were compacted away.
// nextIndex then moves past what was sent (pipelining); a gap left by a
// lost message is repaired when the follower rejects the next one, or by
// the next heartbeat. It returns false if it sent nothing because a
// snapshot was sent to p a moment ago.
func (c *Cluster) sendAppend(n *raftNode, p int) bool {
	next, ok := n.nextIndex[p]
	if !ok || next < 1 {
		next = n.log.lastIndex() + 1
	}
	if next <= n.log.snapIndex {
		// A snapshot is big: send it at most once per election timeout
		// to a peer that has not acknowledged it (it may be down, or still
		// installing), not with every heartbeat.
		if at, ok := n.snapSentAt[p]; ok && c.now-at < n.cfg.ElectionTimeoutMin {
			return false
		}
		n.snapSentAt[p] = c.now
		c.send(n.id, p, InstallSnapshot{Term: n.term, Leader: n.id, Snap: n.snapshot, SentAt: c.now})
		n.stats.snapshotsSent++
		n.nextIndex[p] = n.log.snapIndex + 1
		return true
	}
	prevTerm, _ := n.log.term(next - 1)
	es := n.log.from(next, n.maxEntries())
	c.send(n.id, p, AppendEntries{Term: n.term, Leader: n.id, PrevLogIndex: next - 1, PrevLogTerm: prevTerm,
		Entries: es, LeaderCommit: n.commitIndex, SentAt: c.now})
	n.nextIndex[p] = next + len(es)
	return true
}

// handleAppend runs the follower side of AppendEntries once the term
// checks passed: the consistency check, conflict truncation, append and
// commit.
func (c *Cluster) handleAppend(n *raftNode, m AppendEntries) AppendEntriesReply {
	r := AppendEntriesReply{Term: n.term, From: n.id, SentAt: m.SentAt}
	prev, prevTerm, es := m.PrevLogIndex, m.PrevLogTerm, m.Entries
	if prev < n.log.snapIndex {
		// Everything up to the snapshot is committed here, so it matches
		// the leader's log; skip that part.
		skip := n.log.snapIndex - prev
		if skip >= len(es) {
			r.Success, r.MatchIndex = true, prev+len(es)
			return r
		}
		es, prev, prevTerm = es[skip:], n.log.snapIndex, n.log.snapTerm
	}
	if prev > n.log.lastIndex() {
		// A gap: an earlier message was lost or is still in flight.
		r.ConflictIndex = n.log.lastIndex() + 1
		return r
	}
	if t, _ := n.log.term(prev); t != prevTerm {
		// Our entry at prev comes from another leader. Point the leader at
		// the first entry of that term so it can skip the whole term in
		// one round trip instead of one entry at a time.
		i := prev
		for i-1 > n.log.snapIndex {
			if tt, _ := n.log.term(i - 1); tt != t {
				break
			}
			i--
		}
		r.ConflictIndex = i
		return r
	}
	for i, e := range es {
		if e.Index <= n.log.lastIndex() {
			if t, _ := n.log.term(e.Index); t == e.Term {
				continue // already have it (a duplicate or re-sent message)
			}
			c.truncate(n, e.Index)
		}
		c.appendEntries(n, es[i:])
		break
	}
	last := prev + len(es)
	// Only entries known to match the leader may be committed: an older
	// tail beyond last could still be a deposed leader's.
	if nc := min(m.LeaderCommit, last); nc > n.commitIndex {
		n.commitIndex = nc
		c.apply(n)
	}
	r.Success, r.MatchIndex = true, last
	return r
}

// truncate drops a conflicting suffix of n's log, starting at index from.
// Only uncommitted entries can conflict; truncating a committed one would
// be a safety bug, and is recorded as one.
func (c *Cluster) truncate(n *raftNode, from int) {
	if from <= n.commitIndex {
		c.record(n.id, "safety-violation", n.term, fmt.Sprintf("truncating committed entry %d", from))
	}
	dropped := n.log.lastIndex() - from + 1
	n.stats.entriesTruncated += dropped
	c.record(n.id, "truncate", n.term, fmt.Sprintf("dropped %d uncommitted entries from index %d", dropped, from))
	// Proposals waiting for these entries stay open: the entry that replaces
	// them is not committed yet, and if its leader dies first, another node
	// that still holds the dropped entry may win and commit it after all.
	// apply decides once an entry has committed there.
	n.log.truncateFrom(from)
	n.members = n.configAt(n.log.lastIndex())
}

// handleAppendReply runs the leader side: track what each follower has,
// advance the commit index, or back up and retry after a mismatch.
func (c *Cluster) handleAppendReply(n *raftNode, m AppendEntriesReply) {
	n.lastAck[m.From] = c.now
	if m.SentAt > n.ackSent[m.From] {
		n.ackSent[m.From] = m.SentAt
	}
	n.stats.appendRTT.Observe(float64(c.now - m.SentAt))
	if m.Success {
		delete(n.snapSentAt, m.From)
		if m.MatchIndex > n.matchIndex[m.From] {
			n.matchIndex[m.From] = m.MatchIndex
		}
		if n.nextIndex[m.From] < n.matchIndex[m.From]+1 {
			n.nextIndex[m.From] = n.matchIndex[m.From] + 1
		}
		if n.nextIndex[m.From] <= n.log.lastIndex() {
			// One message holds at most maxEntries. Send the next batch now,
			// not with the next heartbeat.
			n.dirty = true
		}
		c.advanceCommit(n)
		c.maybeSendTimeoutNow(n, m.From)
		return
	}
	next := max(n.matchIndex[m.From]+1, m.ConflictIndex)
	n.nextIndex[m.From] = min(next, n.log.lastIndex()+1)
	c.sendAppend(n, m.From)
}

// advanceCommit commits the highest index stored on a majority, provided
// it is from the leader's current term (Raft paper section 5.4.2: an entry
// from an earlier term may be on a majority and still be overwritten, so
// it only commits indirectly, below a current-term entry).
func (c *Cluster) advanceCommit(n *raftNode) {
	if n.role != Leader {
		return
	}
	var ms []int
	if n.isMember(n.id) {
		ms = append(ms, n.log.lastIndex())
	}
	for _, p := range n.peers() {
		ms = append(ms, n.matchIndex[p])
	}
	maj := n.majority()
	if len(ms) < maj {
		return
	}
	sort.Sort(sort.Reverse(sort.IntSlice(ms)))
	idx := ms[maj-1]
	if t, ok := n.log.term(idx); idx > n.commitIndex && ok && t == n.term {
		n.commitIndex = idx
		c.apply(n)
	}
}

// apply feeds committed entries to the state machine in log order and
// finishes the proposals waiting for them.
func (c *Cluster) apply(n *raftNode) {
	for n.lastApplied < n.commitIndex {
		e := n.log.entry(n.lastApplied + 1)
		out := n.kv.apply(e)
		n.lastApplied = e.Index
		if p := n.pending[e.Index]; p != nil {
			delete(n.pending, e.Index)
			switch {
			case e.Term != p.Term:
				c.finish(n, p, ErrLost)
			case out == writeStale:
				c.finish(n, p, ErrStaleSeq)
			case out == writeReused:
				c.finish(n, p, ErrSeqReused)
			default:
				p.duplicate = out == writeRepeated
				c.finish(n, p, nil)
			}
		}
	}
	c.dropLostProposals(n)
	if n.role == Leader && !n.isMember(n.id) && n.configIndex() <= n.commitIndex {
		// The configuration that removed this leader has committed: it
		// hands over by stepping down (Raft thesis 4.2.2).
		c.stepDown(n)
		c.record(n.id, "step-down", n.term, "removed from the configuration")
	}
	c.maybeSnapshot(n)
}

// dropLostProposals fails the proposals after the last applied entry that
// can no longer commit: terms never go down along a log, so once an entry
// of term t is committed, nothing of an earlier term can commit behind it.
func (c *Cluster) dropLostProposals(n *raftNode) {
	t, _ := n.log.term(n.lastApplied)
	if n.pendingChecked == t {
		return
	}
	n.pendingChecked = t
	for i, p := range n.pending {
		if i > n.lastApplied && p.Term < t {
			delete(n.pending, i)
			c.finish(n, p, ErrLost)
		}
	}
}

// dropLeaderState fails the leader-only work of a node that stopped
// leading: reads in progress and a leadership transfer. Pending writes are
// kept: they may still commit under the next leader.
func (c *Cluster) dropLeaderState(n *raftNode) {
	for _, r := range n.reads {
		c.finishRead(r, NotLeaderError{Leader: 0})
	}
	n.reads = nil
	n.transferTo, n.timeoutSent, n.dirty, n.readWanted = 0, false, false, false
}

// LogEntries returns a copy of the entries node id still keeps (those
// after its last snapshot).
func (c *Cluster) LogEntries(id int) []Entry {
	c.mu.Lock()
	defer c.mu.Unlock()
	n, ok := c.nodes[id]
	if !ok {
		return nil
	}
	return append([]Entry(nil), n.log.entries...)
}

// Members returns node id's current configuration.
func (c *Cluster) Members(id int) []int {
	c.mu.Lock()
	defer c.mu.Unlock()
	if n, ok := c.nodes[id]; ok {
		return append([]int(nil), n.members...)
	}
	return nil
}

// Await ticks until the proposal finishes or maxTicks pass (simulation
// only; with a real-time ticker use WaitUntil).
func (c *Cluster) Await(p *Proposal, maxTicks int) (done bool, err error) {
	c.RunUntil(maxTicks, func() bool { d, _ := p.Result(); return d })
	return p.Result()
}

// Ready reports whether node id leads and can serve writes and reads at
// once: it has committed an entry of its term and is not handing over.
func (c *Cluster) Ready(id int) bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	n, ok := c.nodes[id]
	return ok && n.up && n.role == Leader && n.committedInTerm() && n.transferTo == 0
}

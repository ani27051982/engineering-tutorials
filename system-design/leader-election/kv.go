// The replicated state machine: a key-value map with per-client sessions
// that make retried writes idempotent.
//
// Author: Animesh Kumar Dubey

package election

import (
	"crypto/sha256"
	"fmt"
	"sort"
)

// KV is the state machine every node builds by applying committed log
// entries in order. Because every node applies the same entries in the
// same order, every node ends up with the same map (State Machine Safety).
//
// Sessions remember the last write applied per Client. A client that
// timed out and retried may get its write into the log twice; the second
// copy is recognised and skipped, so the write happens exactly once.
//
// One remembered write per client is enough because of a rule the client
// must keep: one write at a time, with a Seq that grows. A write that breaks
// it is refused (ErrStaleSeq, ErrSeqReused), never taken for a repeat.
type KV struct {
	data     map[string]string
	sessions map[string]Session
	applied  int
	window   int // how many entries a session outlives the client's last write
}

// Session is what the state machine remembers of one client: its last
// applied write, and where in the log the client was last seen.
type Session struct {
	Seq   uint64   `json:"seq"`
	Sum   [32]byte `json:"sum"` // of the write, to tell a repeat from a reused Seq
	Index int      `json:"index"`
}

// DefaultSessionWindow is how many log entries a session is kept after its
// client's last write. A retry that comes later than that is applied again,
// so the window must be longer than clients keep retrying: at 1,000 writes/s
// this is 100 s.
const DefaultSessionWindow = 100_000

// NewKV returns an empty state machine.
func NewKV() *KV {
	return &KV{data: map[string]string{}, sessions: map[string]Session{}, window: DefaultSessionWindow}
}

// writeOutcome says what applying an entry did.
type writeOutcome int

const (
	writeApplied  writeOutcome = iota
	writeRepeated              // the client's last write again: nothing to do
	writeStale                 // older than the client's last write: refused
	writeReused                // the last write's Seq with other contents: refused
)

// sum identifies a write's contents.
func (c Command) sum() [32]byte {
	return sha256.Sum256([]byte(fmt.Sprintf("%s %d %s %s", c.Kind, len(c.Key), c.Key, c.Value)))
}

// Apply executes one committed entry and reports whether it was a
// duplicate of a write already applied.
func (k *KV) Apply(e Entry) (duplicate bool) { return k.apply(e) == writeRepeated }

func (k *KV) apply(e Entry) writeOutcome {
	k.applied = e.Index
	k.expireSessions()
	cmd := e.Cmd
	if cmd.Kind != "put" && cmd.Kind != "delete" {
		return writeApplied // noop and config entries change no data
	}
	if cmd.Client != "" {
		s, sum := k.sessions[cmd.Client], cmd.sum()
		switch {
		case cmd.Seq < s.Seq:
			return writeStale
		case cmd.Seq == s.Seq && sum != s.Sum:
			return writeReused
		case cmd.Seq == s.Seq:
			s.Index = e.Index
			k.sessions[cmd.Client] = s
			return writeRepeated
		}
		k.sessions[cmd.Client] = Session{Seq: cmd.Seq, Sum: sum, Index: e.Index}
	}
	if cmd.Kind == "put" {
		k.data[cmd.Key] = cmd.Value
	} else {
		delete(k.data, cmd.Key)
	}
	return writeApplied
}

// expireSessions drops the sessions of clients that have not written for
// window entries. It looks only at log positions, never at a clock, so every
// node drops the same sessions at the same entry. It runs ten times per
// window, which keeps at most 1.1 windows of sessions.
func (k *KV) expireSessions() {
	if k.applied%max(k.window/10, 1) != 0 {
		return
	}
	for client, s := range k.sessions {
		if s.Index < k.applied-k.window {
			delete(k.sessions, client)
		}
	}
}

// Get returns the value of key.
func (k *KV) Get(key string) (string, bool) {
	v, ok := k.data[key]
	return v, ok
}

// Len returns the number of keys.
func (k *KV) Len() int { return len(k.data) }

// Keys returns the keys in order.
func (k *KV) Keys() []string {
	out := make([]string, 0, len(k.data))
	for key := range k.data {
		out = append(out, key)
	}
	sort.Strings(out)
	return out
}

func copyStrings(m map[string]string) map[string]string {
	out := make(map[string]string, len(m))
	for k, v := range m {
		out[k] = v
	}
	return out
}

func copySessions(m map[string]Session) map[string]Session {
	out := make(map[string]Session, len(m))
	for k, v := range m {
		out[k] = v
	}
	return out
}

// StateMachine returns a copy of node id's key-value map.
func (c *Cluster) StateMachine(id int) map[string]string {
	c.mu.Lock()
	defer c.mu.Unlock()
	if n, ok := c.nodes[id]; ok {
		return copyStrings(n.kv.data)
	}
	return nil
}

// AppliedSeq returns the sequence number of client's last write that node
// id has applied (0 if it has none, or the session has expired).
func (c *Cluster) AppliedSeq(id int, client string) uint64 {
	c.mu.Lock()
	defer c.mu.Unlock()
	if n, ok := c.nodes[id]; ok {
		return n.kv.sessions[client].Seq
	}
	return 0
}

// The replicated state machine: a key-value map with per-client sessions
// that make retried writes idempotent.
//
// Author: Animesh Kumar Dubey

package election

import "sort"

// KV is the state machine every node builds by applying committed log
// entries in order. Because every node applies the same entries in the
// same order, every node ends up with the same map (State Machine Safety).
//
// Sessions remember the highest Seq applied per Client. A client that
// timed out and retried may get its write into the log twice; the second
// copy is recognised and skipped, so the write happens exactly once.
type KV struct {
	data     map[string]string
	sessions map[string]uint64
	applied  int
}

// NewKV returns an empty state machine.
func NewKV() *KV { return &KV{data: map[string]string{}, sessions: map[string]uint64{}} }

// Apply executes one committed entry and reports whether it was a
// duplicate of a write already applied.
func (k *KV) Apply(e Entry) (duplicate bool) {
	k.applied = e.Index
	cmd := e.Cmd
	if cmd.Kind != "put" && cmd.Kind != "delete" {
		return false // noop and config entries change no data
	}
	if cmd.Client != "" {
		if cmd.Seq <= k.sessions[cmd.Client] {
			return true
		}
		k.sessions[cmd.Client] = cmd.Seq
	}
	if cmd.Kind == "put" {
		k.data[cmd.Key] = cmd.Value
	} else {
		delete(k.data, cmd.Key)
	}
	return false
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

func copySessions(m map[string]uint64) map[string]uint64 {
	out := make(map[string]uint64, len(m))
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

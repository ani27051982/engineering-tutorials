// The decision log: one line per check, for audits ("who could open this on
// Tuesday, and why?") and for debugging. It holds names and versions, never
// a login token, a freshness token or a key.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"encoding/json"
	"io"
	"sync"
)

// DecisionLog writes decisions as JSON lines and keeps the latest ones in
// memory. It is safe for concurrent use.
type DecisionLog struct {
	mu     sync.Mutex
	out    *json.Encoder
	recent []Decision
	next   int
	counts map[[2]string]int64 // answer, source or reason -> number
}

// NewDecisionLog creates a log that writes to w and keeps the last keep
// decisions.
func NewDecisionLog(w io.Writer, keep int) *DecisionLog {
	e := json.NewEncoder(w)
	e.SetEscapeHTML(false)
	return &DecisionLog{out: e, recent: make([]Decision, 0, keep), counts: map[[2]string]int64{}}
}

// Add writes one decision.
func (l *DecisionLog) Add(d Decision) {
	key := [2]string{"denied", d.Source}
	if d.Refused != "" {
		key = [2]string{"refused", d.Refused}
	} else if d.Allowed {
		key[0] = "allowed"
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	l.counts[key]++
	_ = l.out.Encode(d) // a full disk must not turn into a wrong answer
	if len(l.recent) < cap(l.recent) {
		l.recent = append(l.recent, d)
	} else if len(l.recent) > 0 {
		l.recent[l.next] = d
		l.next = (l.next + 1) % len(l.recent)
	}
}

// Recent returns the kept decisions, oldest first.
func (l *DecisionLog) Recent() []Decision {
	l.mu.Lock()
	defer l.mu.Unlock()
	return append(append([]Decision(nil), l.recent[l.next:]...), l.recent[:l.next]...)
}

// Counts returns how many decisions there were by answer (allowed, denied,
// refused) and by source or reason.
func (l *DecisionLog) Counts() map[[2]string]int64 {
	l.mu.Lock()
	defer l.mu.Unlock()
	out := map[[2]string]int64{}
	for k, n := range l.counts {
		out[k] = n
	}
	return out
}

// Helpers of the unit tests.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"bytes"
	"context"
	"errors"
	"io"
	"log/slog"
	"sync"
	"testing"
	"time"
)

var ctx0 = context.Background()

func obj(t *testing.T, s string) Object {
	t.Helper()
	o, err := ParseObject(s)
	if err != nil {
		t.Fatal(err)
	}
	return o
}

func set(t *testing.T, s string) Subject {
	t.Helper()
	x, err := ParseSubject(s)
	if err != nil {
		t.Fatal(err)
	}
	return x
}

func adds(tuples ...string) []Change {
	var out []Change
	for _, s := range tuples {
		out = append(out, Change{Add: true, Tuple: MustTuple(s)})
	}
	return out
}

func removes(tuples ...string) []Change {
	out := adds(tuples...)
	for i := range out {
		out[i].Add = false
	}
	return out
}

func question(s string) Ask {
	t := MustTuple(s)
	return Ask{t.Set(), t.Subject.Object}
}

func request(s, token string) CheckRequest {
	q := question(s)
	return CheckRequest{Object: q.Set.Object, Relation: q.Set.Relation, User: q.User, Token: token}
}

func wantErr(t *testing.T, got, want error) {
	t.Helper()
	if !errors.Is(got, want) {
		t.Fatalf("got error %v, want %v", got, want)
	}
}

func mustWrite(t *testing.T, m *Main, changes []Change) Snapshot {
	t.Helper()
	s, err := m.Write(ctx0, changes, nil)
	if err != nil {
		t.Fatal(err)
	}
	return s
}

// lab is a cluster on a virtual clock whose regions follow the log whenever
// the clock moves.
func lab(t *testing.T, cfg ClusterConfig) (*Cluster, *ManualClock) {
	t.Helper()
	clock := NewManualClock(Epoch)
	cfg.Clock = clock
	cfg.Check.NoHedge = true
	c, err := NewCluster(cfg)
	if err != nil {
		t.Fatal(err)
	}
	clock.OnMove(c.Pump)
	return c, clock
}

func eventually(t *testing.T, what string, ok func() bool) {
	t.Helper()
	for end := time.Now().Add(10 * time.Second); !ok(); time.Sleep(time.Millisecond) {
		if time.Now().After(end) {
			t.Fatalf("still not: %s", what)
		}
	}
}

// lockedWriter collects what several goroutines write.
type lockedWriter struct {
	mu sync.Mutex
	b  *bytes.Buffer
}

func newLockedWriter(b *bytes.Buffer) *lockedWriter { return &lockedWriter{b: b} }

func (w *lockedWriter) Write(p []byte) (int, error) {
	w.mu.Lock()
	defer w.mu.Unlock()
	return w.b.Write(p)
}

func (w *lockedWriter) String() string {
	w.mu.Lock()
	defer w.mu.Unlock()
	return w.b.String()
}

func jsonLogger(w io.Writer) *slog.Logger { return slog.New(slog.NewJSONHandler(w, nil)) }

// total is how many requests have been counted.
func (r *requestStats) total() int {
	r.mu.Lock()
	defer r.mu.Unlock()
	return int(r.buckets[len(latencyBounds)])
}

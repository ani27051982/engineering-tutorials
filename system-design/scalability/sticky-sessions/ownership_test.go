// Unit tests for the rules that keep a cart whole while its session moves:
// visits of the stick table, epochs, lifetimes and caps.
//
// Author: Animesh Kumar Dubey

package sticky

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"sync"
	"testing"
	"time"
)

func enter(t *testing.T, st *StickTable, key, node string) *Visit {
	t.Helper()
	v, err := st.Enter(context.Background(), key, node, 0, Epoch)
	if err != nil {
		t.Fatal(err)
	}
	return v
}

// try enters with a context that has already ended, so it never waits.
func try(st *StickTable, key, node string) (*Visit, error) {
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	return st.Enter(ctx, key, node, 0, Epoch)
}

// Requests to the session's node run side by side; a request to another node
// moves the session, and that one runs alone.
func TestSessionMovesAlone(t *testing.T) {
	st := NewStickTable(time.Hour, 0)
	first := enter(t, st, "u", "b1")
	if _, err := try(st, "u", "b1"); !errors.Is(err, ErrSessionBusy) {
		t.Fatalf("a second request passed the first one of an unknown session: %v", err)
	}
	first.Leave(Held, Stamp{first.Epoch, 1}, "b2", "b2", Epoch)

	a, b := enter(t, st, "u", "b1"), enter(t, st, "u", "b1")
	if _, err := try(st, "u", "b3"); !errors.Is(err, ErrSessionBusy) {
		t.Fatal("the session moved while two requests were under way")
	}
	a.Leave(Held, a.Want, "b2", "b2", Epoch)
	b.Leave(Held, b.Want, "b2", "b2", Epoch)
	move := enter(t, st, "u", "b3")
	if l := move.Lookup(true); l.From != "b1" || l.FromReplica != "b2" || !l.Existing || l.Epoch <= first.Epoch {
		t.Fatalf("lookup of the move: %+v", l)
	}
	if _, err := try(st, "u", "b3"); !errors.Is(err, ErrSessionBusy) {
		t.Fatal("a second request passed the move")
	}
	move.Leave(Held, Stamp{move.Epoch, 1}, "b4", "b4", Epoch)
	if n, _ := st.Node("u", Epoch); n != "b3" {
		t.Fatalf("the session lives on %s, want b3", n)
	}
}

// A request that waits goes on as soon as the one before it is done.
func TestEnterWaitsForTheMove(t *testing.T) {
	st := NewStickTable(time.Hour, 0)
	move := enter(t, st, "u", "b1")
	got := make(chan *Visit)
	for i := 0; i < 3; i++ {
		go func() {
			v, err := st.Enter(context.Background(), "u", "b1", 0, Epoch)
			if err != nil {
				t.Error(err)
			}
			got <- v
		}()
	}
	move.Leave(Held, Stamp{move.Epoch, 1}, "", "b1", Epoch)
	for i := 0; i < 3; i++ {
		v := <-got
		if v == nil {
			t.Fatal("no visit")
		}
		if v.Prev.Node != "b1" || v.Want.Version != 1 {
			t.Fatalf("a waiting request did not see the move: %+v", v)
		}
	}
}

// A move that failed leaves the session where it was, remembers where a copy
// may be now, and never grants the same epoch again.
func TestFailedMoveIsNotRecorded(t *testing.T) {
	st := NewStickTable(time.Hour, 0)
	v := enter(t, st, "u", "b1")
	v.Leave(Held, Stamp{v.Epoch, 3}, "b2", "b2", Epoch)
	lost := enter(t, st, "u", "b3")
	lost.Leave(Unsure, Stamp{}, "b4", "", Epoch) // the answer got lost
	next := enter(t, st, "u", "b5")
	l := next.Lookup(true)
	if l.From != "b1" || l.FromReplica != "b2" || fmt.Sprint(l.Also) != "[b3 b4]" || l.Want.Version != 3 {
		t.Fatalf("after a failed move: %+v", l)
	}
	if next.Epoch <= lost.Epoch+1 {
		t.Fatalf("epoch %d after %d: the late request could collide", next.Epoch, lost.Epoch)
	}
	next.Leave(NotSent, Stamp{Epoch: next.Epoch + 100}, "", "", Epoch) // refused; the backend had seen a higher epoch
	if again := enter(t, st, "u", "b5"); again.Epoch <= next.Epoch+100 {
		t.Fatalf("epoch %d does not go on from the one the backend reported", again.Epoch)
	}
	// Nothing is kept of a session nobody ever saw.
	enter(t, st, "x", "b1").Leave(NotSent, Stamp{}, "", "", Epoch)
	if st.Len() != 1 {
		t.Fatalf("%d entries, want 1", st.Len())
	}
}

// Without a confirmed copy the older places are not forgotten.
func TestPlacesAreKeptUntilACopyIsConfirmed(t *testing.T) {
	st := NewStickTable(time.Hour, 0)
	v := enter(t, st, "u", "b1")
	v.Leave(Held, Stamp{v.Epoch, 1}, "b2", "b2", Epoch)
	w := enter(t, st, "u", "b1")
	w.Leave(Held, Stamp{w.Epoch, 2}, "b3", "", Epoch) // the copy to b3 failed
	r := enter(t, st, "u", "b1")
	if fmt.Sprint(r.Also) != "[b2]" || r.Prev.Secondary != "b3" {
		t.Fatalf("places: %+v", r)
	}
	r.Leave(Held, Stamp{r.Epoch, 2}, "b3", "b3", Epoch)
	if last := enter(t, st, "u", "b1"); len(last.Also) != 0 {
		t.Fatalf("old places kept after the copy was confirmed: %v", last.Also)
	}
}

// Entries with a request under way are neither evicted nor forgotten.
func TestBusyEntriesStay(t *testing.T) {
	st := NewStickTable(time.Second, 1).KeepFor(time.Minute)
	v := enter(t, st, "a", "b1")
	st.Touch("b", "b2", "", Epoch.Add(time.Hour))
	if st.Len() != 2 {
		t.Fatalf("%d entries, want the busy one and the new one", st.Len())
	}
	v.Leave(Held, Stamp{v.Epoch, 1}, "", "b1", Epoch.Add(time.Hour))
	if n, ok := st.Node("a", Epoch.Add(time.Hour)); !ok || n != "b1" {
		t.Fatal("the busy entry was lost")
	}
}

// Epochs: what an earlier owner finishes late never replaces what a later
// owner wrote, however many writes it has.
func TestLateOwnerCannotOverwrite(t *testing.T) {
	st := NewStore()
	if !st.ApplyReplica(Session{ID: "u", Epoch: 7, Version: 3, Items: []string{"new"}}) {
		t.Fatal("first copy")
	}
	if st.ApplyReplica(Session{ID: "u", Epoch: 6, Version: 9, Items: []string{"late"}}) {
		t.Fatal("a copy of an earlier epoch was applied")
	}
	if !st.Holds("u", Stamp{7, 3}) || st.Holds("u", Stamp{7, 2}) {
		t.Fatal("Holds")
	}
	// A request granted epoch 6 finds epoch 7: it has to be tried again, and
	// it does not take the session away from its owner.
	st.Put(Session{ID: "u", Epoch: 7, Version: 3})
	s, src := Resolve(NewStore(), Lookup{ID: "u", Known: true, From: "b1", Migrate: true, Epoch: 6},
		func(_, id string) (Session, bool, error) { s, ok := st.TakeFor(id, 6); return s, ok, nil })
	if src != SourceUnavailable || s.Epoch != 7 {
		t.Fatalf("a late request got %s, epoch %d", src, s.Epoch)
	}
	if cur, _ := st.Get("u"); cur.Replica {
		t.Fatal("the late request took the session from its owner")
	}
}

// Resolve with what the proxy knows: the newest state answered to the user.
func TestResolveNeverStartsAgainWhileACopyMayExist(t *testing.T) {
	copyOf := func(v uint64) *Store {
		st := NewStore()
		st.ApplyReplica(Session{ID: "u", Epoch: 5, Version: v})
		return st
	}
	gone, slow := errors.New("connection refused"), fmt.Errorf("%w: timeout", ErrPeerUnsure)
	for _, c := range []struct {
		name  string
		local *Store
		peers map[string]any // a *Store or an error
		want  uint64
		src   Source
		v     uint64
	}{
		{"slow owner, no copy", NewStore(), map[string]any{"b1": slow, "b2": gone}, 3, SourceUnavailable, 0},
		{"slow owner, older copy", copyOf(2), map[string]any{"b1": slow, "b2": gone}, 3, SourceUnavailable, 0},
		{"slow owner, full copy here", copyOf(3), map[string]any{"b1": slow, "b2": gone}, 3, SourceReplica, 3},
		{"slow owner, full copy there", NewStore(), map[string]any{"b1": slow, "b2": copyOf(3)}, 3, SourcePulled, 3},
		{"dead owner, older copy", copyOf(2), map[string]any{"b1": gone, "b2": gone}, 3, SourceReplica, 2},
		{"both dead", NewStore(), map[string]any{"b1": gone, "b2": gone}, 3, SourceLost, 0},
		{"older copy first, full copy last", NewStore(), map[string]any{"b1": gone, "b2": copyOf(1), "b3": copyOf(3)}, 3, SourcePulled, 3},
		{"empty session, slow owner", NewStore(), map[string]any{"b1": slow}, 0, SourceLocal, 0},
	} {
		l := Lookup{ID: "u", Known: true, Existing: c.want > 0, From: "b1", FromReplica: "b2", Also: []string{"b3"}, Migrate: true, Want: Stamp{5, c.want}, Epoch: 6}
		s, src := Resolve(c.local, l, func(node, id string) (Session, bool, error) {
			switch p := c.peers[node].(type) {
			case error:
				return Session{}, false, p
			case *Store:
				s, ok := p.Take(id)
				return s, ok, nil
			}
			return Session{}, false, nil
		})
		if src != c.src || s.Version != c.v {
			t.Errorf("%s: got %s v%d, want %s v%d", c.name, src, s.Version, c.src, c.v)
		}
		if s.Version > 0 && s.Epoch != 6 {
			t.Errorf("%s: epoch %d, want the granted 6", c.name, s.Epoch)
		}
	}
}

// Bug: nothing ever removed a session from a backend, so memory grew with
// every visitor since the start.
func TestStoreForgetsIdleSessionsAndHasACap(t *testing.T) {
	clock := NewManualClock(Epoch)
	st := NewBoundedStore(clock, time.Hour, 2)
	st.Put(Session{ID: "a", Version: 1})
	clock.Advance(40 * time.Minute)
	st.Put(Session{ID: "b", Version: 1})
	if !st.Full() || st.ApplyReplica(Session{ID: "c", Version: 1}) {
		t.Fatal("a full store took another session")
	}
	if _, ok := st.Get("a"); !ok {
		t.Fatal("a full store dropped a session")
	}
	clock.Advance(40 * time.Minute) // a was used 40 minutes ago, b 40 minutes ago
	if o, _ := st.Counts(); o != 2 {
		t.Fatalf("%d sessions, want 2", o)
	}
	clock.Advance(20 * time.Minute)
	if o, r := st.Counts(); o+r != 0 || st.Full() {
		t.Fatalf("%d sessions an hour after their last use", o+r)
	}
	st.Put(Session{ID: "d", Version: 1})
	st.Delete("d")
	st.Delete("d")
	if len(st.IDs()) != 0 {
		t.Fatal("delete")
	}
}

func TestNeedsCopy(t *testing.T) {
	s := Session{ID: "u", Version: 2, CopyAt: "b2.0", CopiedAt: Epoch}
	for _, c := range []struct {
		name  string
		s     Session
		write bool
		to    string
		after time.Duration
		want  bool
	}{
		{"nothing changed", s, false, "b2.0", 0, false},
		{"a write", s, true, "b2.0", 0, true},
		{"another secondary", s, false, "b3.0", 0, true},
		{"the secondary restarted", s, false, "b2.1", 0, true},
		{"nobody to copy to", s, true, "", 0, false},
		{"an empty session", Session{ID: "u"}, false, "b2.0", 0, false},
		{"the copy will expire soon", s, false, "b2.0", 12 * time.Hour, true},
	} {
		if got := NeedsCopy(c.s, c.write, SourceLocal, c.to, Epoch.Add(c.after), 24*time.Hour); got != c.want {
			t.Errorf("%s: %v", c.name, got)
		}
	}
}

// Bug: a draining node that missed one health check came back as up: the
// drain was forgotten and the node took new sessions again.
func TestDrainSurvivesABlip(t *testing.T) {
	p, clock := testPool(2)
	p.Sticks.Touch("s", "b1", "", clock.Now())
	if err := p.Drain("b1", time.Minute); err != nil {
		t.Fatal(err)
	}
	p.MarkDown("b1")
	p.MarkUp("b1")
	if p.StateOf("b1") != StateDraining {
		t.Fatalf("after a blip the draining node is %s", p.StateOf("b1"))
	}
	p.MarkDown("b1")
	clock.Advance(time.Minute)
	if ev := p.Tick(); len(ev) != 1 || ev[0].Reason != "deadline" || p.StateOf("b1") != StateDrained {
		t.Fatalf("the deadline of a node that is down: %+v, %s", ev, p.StateOf("b1"))
	}
}

func TestPoolRunCountsRestarts(t *testing.T) {
	p, _ := testPool(1)
	p.SawInstance("b1", "x")
	if p.Run("b1") != 0 {
		t.Fatal("the first process is not a restart")
	}
	p.SawInstance("b1", "x")
	p.SawInstance("b1", "y") // restarted between two health checks
	p.MarkDown("b1")
	p.MarkUp("b1")
	p.Add("b1", "http://new")
	if p.Run("b1") != 3 || p.Run("nobody") != 0 {
		t.Fatalf("run %d, want 3", p.Run("b1"))
	}
}

// Bug: an empty secret (an unset variable) was accepted, and everybody can
// sign cookies with an empty key.
func TestCookieMethodRefusesAnEmptySecret(t *testing.T) {
	for _, c := range []*CookieCodec{nil, {}, NewCookieCodec("k1", nil), {Keys: []CookieKey{{"k2", []byte("s")}, {"k1", nil}}}} {
		if _, err := NewMethod("cookie", 0, c); err == nil {
			t.Errorf("codec %+v was accepted", c)
		}
	}
}

func TestValidSID(t *testing.T) {
	for sid, want := range map[string]bool{"0af9": true, "a-b_C": true, "": false, ".": false, "..": false, "a/b": false, "a,b": false, "é": false, string(make([]byte, 129)): false} {
		if validSID(sid) != want {
			t.Errorf("validSID(%q) = %v", sid, !want)
		}
	}
}

func TestParseState(t *testing.T) {
	if s, at, ok := parseState(formatState(Stamp{12, 3}, "b4")); !ok || s != (Stamp{12, 3}) || at != "b4" {
		t.Fatalf("%+v %s %v", s, at, ok)
	}
	for _, v := range []string{"", "none", "1", "x.1.b", "1.x.b", "-1.2.b"} {
		if _, _, ok := parseState(v); ok {
			t.Errorf("%q was accepted", v)
		}
	}
}

// Bug: an asynchronous copy counted as made when it was only on its way. The
// older places of the session were forgotten at once, so a crash of the new
// owner inside the lag cost the whole cart and not only the last writes.
func TestAsyncCopyCountsOnlyOnceItHasArrived(t *testing.T) {
	peer := NewBackend(BackendConfig{ID: "b2"})
	defer peer.Close()
	arrive := make(chan struct{})
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		<-arrive
		peer.Handler().ServeHTTP(w, r)
	}))
	defer srv.Close()
	b := NewBackend(BackendConfig{ID: "b1", Replication: ReplicateAsync, AsyncDelay: time.Nanosecond, Peers: func(string) string { return srv.URL }})
	op := func(item string) string {
		res, err := b.run(opRequest{Lookup: Lookup{ID: "u", Epoch: 1}, Secondary: "b2", Item: item}, "r")
		if err != nil {
			t.Fatal(err)
		}
		return res.State
	}
	if got := op("a"); got != "1.1." {
		t.Errorf("after the write: %q, want no copy yet", got)
	}
	if got := op(""); got != "1.1." {
		t.Errorf("while the copy is on its way: %q", got)
	}
	close(arrive)
	b.async.Wait()
	if got := op(""); got != "1.1.b2" {
		t.Errorf("after it arrived: %q", got)
	}
	b.Close()
	if n := b.metrics.Replication.Value("async", "ok"); n != 1 {
		t.Errorf("%v copies sent, want 1", n)
	}
}

// Bug: a backend that was closing still started asynchronous copies while it
// waited for the ones under way. That can panic (a WaitGroup must not be
// reused while it is waited for), and the write was acknowledged although
// nothing would ever copy it.
func TestClosingBackendStartsNoAsyncCopy(t *testing.T) {
	write := func(b *Backend, id string) error {
		_, err := b.run(opRequest{Lookup: Lookup{ID: id, Epoch: 1}, Secondary: "b2", Item: "a"}, "r")
		return err
	}
	for i := 0; i < 50; i++ {
		b := NewBackend(BackendConfig{ID: "b1", Replication: ReplicateAsync, AsyncDelay: time.Nanosecond})
		var wg sync.WaitGroup
		for k := 0; k < 4; k++ {
			wg.Add(1)
			go func() {
				defer wg.Done()
				for write(b, fmt.Sprint("u", k)) == nil {
				}
			}()
		}
		b.Close()
		wg.Wait() // every writer ends, because the closed backend refuses it
		if err := write(b, "late"); !errors.Is(err, errClosing) {
			t.Fatalf("a write after the close: %v", err)
		}
	}
}

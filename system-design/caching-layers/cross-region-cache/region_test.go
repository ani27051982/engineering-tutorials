// Unit tests for region.go: where a read is answered, what a write leaves
// behind, and a randomised check of the promises behind markers and tokens.
//
// Author: Animesh Kumar Dubey

package crossregion

import (
	"fmt"
	"math/rand/v2"
	"testing"
	"time"
)

// newPair is a main database with row k at version 1 and one region 80 ms
// away that follows it with a lag of 1 s.
func newPair(change func(*RegionConfig)) (*Main, *Region) {
	m := NewMain()
	m.Write("k", "old", Epoch)
	cfg := RegionConfig{Name: "eu", RTT: 80 * time.Millisecond, Lag: time.Second}
	change(&cfg)
	return m, NewRegion(cfg, m, Epoch)
}

func plain(*RegionConfig) {}

func wantAction(t *testing.T, d Decision, a Action, why string) {
	t.Helper()
	if d.Action != a || d.Why != why {
		t.Fatalf("decision %s %q, want %s %q", d.Action, d.Why, a, why)
	}
}

func TestLookupMissThenHit(t *testing.T) {
	_, r := newPair(plain)
	wantAction(t, r.Lookup(Protection{}, "k", 0, 0, at(0)), ActLocal, "")
	row, asOf := r.ReadLocal("k")
	if got := r.Fill(row, asOf, at(0)); got != Stored {
		t.Fatal(got)
	}
	d := r.Lookup(Protection{}, "k", 0, 0, at(0))
	wantAction(t, d, ActCache, "")
	if d.Entry.Value != "old" {
		t.Fatalf("entry %+v", d.Entry)
	}
	wantAction(t, r.Lookup(Protection{AlwaysMain: true}, "k", 0, 0, at(0)), ActMain, WhyAlways)
}

func TestLookupTokenGoesToMainUntilTheRegionHasTheWrite(t *testing.T) {
	m, r := newPair(plain)
	row, asOf := r.ReadLocal("k")
	r.Fill(row, asOf, at(0))
	c := m.Write("other", "x", at(0))
	p := Protection{Token: true}
	r.Pump(at(500 * time.Millisecond))
	wantAction(t, r.Lookup(p, "k", c.Pos, 0, at(500*time.Millisecond)), ActMain, WhyToken)
	wantAction(t, r.Lookup(Protection{}, "k", c.Pos, 0, at(500*time.Millisecond)), ActCache, "") // the mode ignores tokens
	r.Pump(at(time.Second))
	wantAction(t, r.Lookup(p, "k", c.Pos, 0, at(time.Second)), ActCache, "")
	r.Flush()
	wantAction(t, r.Lookup(p, "k", c.Pos, 0, at(time.Second)), ActLocal, "")
}

func TestLookupWaitsOnlyWhenWaitingBeatsTheTrip(t *testing.T) {
	m, r := newPair(func(c *RegionConfig) { c.Lag = 50 * time.Millisecond })
	c := m.Write("k", "new", at(0))
	p := Protection{Token: true}
	r.Pump(at(0))
	wantAction(t, r.Lookup(p, "k", c.Pos, 0, at(0)), ActWait, WhyToken)
	wantAction(t, r.Lookup(p, "k", c.Pos, 80*time.Millisecond, at(0)), ActMain, WhyToken) // waited one round trip
	r.PauseStream()
	wantAction(t, r.Lookup(p, "k", c.Pos, 0, at(10*time.Second)), ActMain, WhyToken) // the stream is stuck
	r.SetLag(20 * time.Millisecond)
	r.ResumeStream(at(10 * time.Second))
	if n := r.Pump(at(10020 * time.Millisecond)); n != 1 {
		t.Fatalf("%d records after the resume", n)
	}
	wantAction(t, r.Lookup(p, "k", c.Pos, 0, at(10020*time.Millisecond)), ActLocal, "")
}

func TestStalenessLimitStopsLocalAnswers(t *testing.T) {
	m, r := newPair(func(c *RegionConfig) { c.StaleLimit = 5 * time.Second })
	row, asOf := r.ReadLocal("k")
	r.Fill(row, asOf, at(0))
	r.Pump(at(0))
	r.PauseStream()
	wantAction(t, r.Lookup(Protection{}, "k", 0, 0, at(4*time.Second)), ActCache, "")
	if _, ok := r.StaleAnswer("k", at(4*time.Second)); !ok {
		t.Fatal("no stale answer inside the limit")
	}
	wantAction(t, r.Lookup(Protection{}, "k", 0, 0, at(4001*time.Millisecond)), ActMain, WhyTooOld)
	if _, ok := r.StaleAnswer("k", at(4001*time.Millisecond)); ok {
		t.Fatal("a stale answer beyond the limit")
	}
	if n := m.Write("k", "new", at(5*time.Second)); r.Stats(at(5*time.Second)).Backlog != n.Pos-1 {
		t.Fatalf("stats %+v", r.Stats(at(5*time.Second)))
	}
}

func TestStaleAnswerPrefersTheNewerCopyAndNeverInventsAMissingRow(t *testing.T) {
	m, r := newPair(plain)
	if row, ok := r.StaleAnswer("k", at(0)); !ok || row.Value != "old" {
		t.Fatalf("from the replica: %+v %v", row, ok)
	}
	c := m.Write("k", "new", at(0))
	r.Fill(Row{Key: "k", Value: "new", Version: c.Pos}, c.Pos, at(0)) // read from the main region
	if row, ok := r.StaleAnswer("k", at(0)); !ok || row.Value != "new" {
		t.Fatalf("from the cache: %+v %v", row, ok)
	}
	if _, ok := r.StaleAnswer("missing", at(0)); ok {
		t.Fatal("a missing row answered without the main region")
	}
}

func TestWriteSetsTheMarkerBeforeAndDeletesTheEntryAfter(t *testing.T) {
	m, r := newPair(plain)
	p := Protection{Marker: true}
	row, asOf := r.ReadLocal("k")
	r.Fill(row, asOf, at(0))
	tk := r.BeginWrite(p, "k", at(0))
	wantAction(t, r.Lookup(p, "k", 0, 0, at(0)), ActCache, "") // not committed yet: the old value is right
	c := m.Write("k", "new", at(40*time.Millisecond))
	r.FinishWrite(tk, c.Pos, at(80*time.Millisecond))
	wantAction(t, r.Lookup(p, "k", 0, 0, at(80*time.Millisecond)), ActMain, WhyMarker)
	wantAction(t, r.Lookup(Protection{}, "k", 0, 0, at(80*time.Millisecond)), ActLocal, "")
	if got := r.Fill(row, asOf, at(80*time.Millisecond)); got != TooOld {
		t.Fatalf("the old value came back: %s", got)
	}
	r.Pump(at(1040 * time.Millisecond))
	wantAction(t, r.Lookup(p, "k", 0, 0, at(1040*time.Millisecond)), ActLocal, "")
	if n := r.Stats(at(1040 * time.Millisecond)).Markers; n != 0 {
		t.Fatalf("%d markers left", n)
	}
}

func TestAbortedWriteTakesItsMarkerBack(t *testing.T) {
	_, r := newPair(plain)
	p := Protection{Marker: true}
	r.AbortWrite(r.BeginWrite(p, "k", at(0)))
	wantAction(t, r.Lookup(p, "k", 0, 0, at(0)), ActLocal, "")
	r.AbortWrite(r.BeginWrite(Protection{}, "k", at(0))) // no marker to take back
}

func TestMainRegionReadsItselfAndNeedsNoMarkers(t *testing.T) {
	m := NewMain()
	m.Write("k", "old", Epoch)
	r := NewRegion(RegionConfig{Name: "us", IsMain: true}, m, Epoch)
	p := Protection{Marker: true, Token: true, AlwaysMain: true}
	row, asOf := r.ReadLocal("k")
	r.Fill(row, asOf, at(0))
	tk := r.BeginWrite(p, "k", at(0))
	c := m.Write("k", "new", at(0))
	r.Pump(at(0))
	r.FinishWrite(tk, c.Pos, at(0))
	if st := r.Stats(at(0)); st.Markers != 0 || st.Backlog != 0 || st.Applied != 1 || st.Entries != 0 {
		t.Fatalf("stats %+v", st)
	}
	wantAction(t, r.Lookup(p, "k", c.Pos, 0, at(0)), ActLocal, "")
	if row, _ := r.ReadLocal("k"); row.Value != "new" || !r.IsMain() || r.Name() != "us" || r.RTT() != 0 {
		t.Fatalf("main region reads %+v", row)
	}
}

func TestLostDeletesAreCountedAndAFlushRepairsTheRegion(t *testing.T) {
	m, r := newPair(plain)
	row, asOf := r.ReadLocal("k")
	r.Fill(row, asOf, at(0))
	c := m.Write("k", "new", at(0))
	r.DropDeletes(true)
	r.Pump(at(time.Second))
	r.DropDeletes(false)
	now := at(time.Second)
	if e, ok := r.Peek("k", now); !ok || e.Value != "old" || r.Stats(now).LostDeletes != 1 {
		t.Fatalf("entry %+v %v, stats %+v", e, ok, r.Stats(now))
	}
	// The entry cannot prove itself to a token, and the replica can answer.
	wantAction(t, r.Lookup(Protection{Token: true}, "k", c.Pos, 0, now), ActLocal, "")
	if n := r.Flush(); n != 1 {
		t.Fatalf("flushed %d", n)
	}
	wantAction(t, r.Lookup(Protection{}, "k", 0, 0, now), ActLocal, "")
}

// TestPromisesHoldForRandomInterleavings plays random writes, delayed fills,
// copies from a peer, flushes, stream pauses and lost deletes, and checks
// after every step what the region promises:
//
//   - a read with a token is never answered here with less than the token covers;
//   - a read in the writer's region that respects markers never misses a write
//     that was acknowledged there. This one needs the stream's deletes, so it
//     is not checked in the runs that lose some: the stream clears the marker,
//     and a cache node that restarted has nothing left that refuses an old fill;
//   - when everything has arrived and no delete was lost, no old value is cached.
func TestPromisesHoldForRandomInterleavings(t *testing.T) {
	for seed := uint64(1); seed <= 150; seed++ {
		rng := rand.New(rand.NewPCG(seed, 1))
		loseDeletes := seed%3 == 0
		m := NewMain()
		keys := []string{"a", "b", "c"}
		history := map[string][]int64{} // key -> positions of its writes
		for _, k := range keys {
			history[k] = append(history[k], m.Write(k, "v", Epoch).Pos)
		}
		cfg := RegionConfig{Name: "eu", RTT: 80 * time.Millisecond, Lag: 300 * time.Millisecond, Jitter: 0.5, TTL: time.Hour, FloorTTL: 2 * time.Second}
		r := NewRegion(cfg, m, Epoch)
		cfg.Name, cfg.Lag = "ap", 900*time.Millisecond
		peer := NewRegion(cfg, m, Epoch)
		acked := map[string]int64{}
		type fill struct {
			row  Row
			asOf int64
		}
		var fills []fill
		var writes []struct {
			t   WriteTicket
			key string
			pos int64
		}
		now := Epoch
		check := func(step int) {
			for _, k := range keys {
				token := rng.Int64N(m.Pos() + 1)
				need := int64(0)
				for _, pos := range history[k] {
					if pos <= token {
						need = pos
					}
				}
				for _, c := range []struct {
					p    Protection
					need int64
					what string
				}{{Protection{Token: true}, need, "token"}, {Protection{Marker: true}, acked[k], "marker"}} {
					d := r.Lookup(c.p, k, token, 0, now)
					got := d.Entry.Row
					if d.Action == ActLocal {
						got, _ = r.ReadLocal(k)
					}
					if (d.Action == ActLocal || d.Action == ActCache) && got.Version < c.need && !(loseDeletes && c.what == "marker") {
						t.Fatalf("seed %d step %d: %s read of %s answered version %d from %s, want at least %d", seed, step, c.what, k, got.Version, d.Action, c.need)
					}
				}
			}
		}
		for step := 0; step < 300; step++ {
			now = now.Add(time.Duration(rng.IntN(60)) * time.Millisecond)
			r.Pump(now)
			peer.Pump(now)
			k := keys[rng.IntN(len(keys))]
			switch rng.IntN(10) {
			case 0, 1: // a write from this region, in flight for a while
				tk := r.BeginWrite(Protection{Marker: true}, k, now)
				pos := m.Write(k, fmt.Sprint(step), now).Pos
				history[k] = append(history[k], pos)
				writes = append(writes, struct {
					t   WriteTicket
					key string
					pos int64
				}{tk, k, pos})
			case 2:
				if len(writes) > 0 {
					i := rng.IntN(len(writes)) // answers arrive in any order
					w := writes[i]
					writes = append(writes[:i], writes[i+1:]...)
					r.FinishWrite(w.t, w.pos, now)
					acked[w.key] = max(acked[w.key], w.pos)
				}
			case 3: // a write from somewhere else
				history[k] = append(history[k], m.Write(k, "w", now).Pos)
			case 4, 5: // a read starts: here or in the main region
				row, asOf := r.ReadLocal(k)
				if rng.IntN(3) == 0 {
					row, asOf = m.Read(k)
				}
				fills = append(fills, fill{row, asOf})
			case 6, 7: // a read ends
				if len(fills) > 0 {
					i := rng.IntN(len(fills))
					r.Fill(fills[i].row, fills[i].asOf, now)
					fills = append(fills[:i], fills[i+1:]...)
				}
			case 8: // warm up from the peer
				row, asOf := peer.ReadLocal(k)
				peer.Fill(row, asOf, now)
				if e, ok := peer.Peek(k, now); ok {
					r.AddFromPeer(e, now)
				}
			case 9:
				switch rng.IntN(6) {
				case 0:
					r.Flush()
				case 1:
					r.PauseStream()
				case 2:
					r.ResumeStream(now)
				case 3:
					r.DropDeletes(loseDeletes)
				case 4:
					r.DropDeletes(false)
				}
			}
			check(step)
		}
		if loseDeletes {
			continue
		}
		for _, w := range writes {
			r.FinishWrite(w.t, w.pos, now)
		}
		r.ResumeStream(now)
		r.Pump(now.Add(time.Minute))
		for _, k := range keys {
			row, _ := m.Read(k)
			if e, ok := r.Peek(k, now); ok && e.Version != row.Version {
				t.Fatalf("seed %d: %s is cached at version %d after everything arrived, the main region has %d", seed, k, e.Version, row.Version)
			}
			if r.Lookup(Protection{Marker: true}, k, 0, 0, now).Action == ActMain {
				t.Fatalf("seed %d: a marker for %s is left", seed, k)
			}
		}
	}
}

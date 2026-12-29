// A seeded random search over failures: writes in every commit mode while
// nodes crash, restart, pause and are cut off, at random points between two
// events, with several failovers in a row, relays and a tiny WAL. After
// every step it checks what the lesson promises:
//
//   - at most one node accepts writes, and one node per epoch;
//   - every write a quorum acknowledged is on the primary;
//   - a node with lag 0 has exactly the primary's data;
//
// and at the end that writes come back as soon as a majority of the members
// is up, and that every node catches up. A failure names its seed, and the
// same seed gives the same run.
//
// Author: Animesh Kumar Dubey

package repl

import (
	"fmt"
	"math/rand/v2"
	"testing"
	"time"
)

type chaos struct {
	c       *Cluster
	r       *rand.Rand
	members []string // the primary and its direct replicas: they vote
	all     []string
	writes  []*Commit
	writer  map[uint64]string // epoch -> the node that accepted writes in it
}

func newChaos(seed uint64) *chaos {
	r := rand.New(rand.NewPCG(seed, 7))
	n := 1 + r.IntN(5)
	cfg := Config{Replicas: StandardReplicas(n), Seed: seed + 1, AckTimeout: 60 * time.Millisecond,
		LeaseTTL:    time.Duration(60+r.IntN(200)) * time.Millisecond,
		PromoteCost: time.Duration(2+r.IntN(20)) * time.Millisecond}
	for i := r.IntN(4); i > 0; i-- { // relayed replicas, also behind each other
		up := cfg.Replicas[r.IntN(len(cfg.Replicas))].ID
		cfg.Replicas = append(cfg.Replicas, NodeSpec{ID: fmt.Sprintf("leaf-%d", i), Zone: "us-east-1b", Region: "us-east-1", Upstream: up})
	}
	if r.IntN(2) == 0 {
		cfg.WALRetainBytes = uint64(1 + r.IntN(1500))
		cfg.ReplicationSlots = r.IntN(3) == 0
	}
	c := New(cfg)
	c.Load(map[string]string{"init:0": "0", "init:1": "1"})
	return &chaos{c: c, r: r, members: c.Nodes()[:1+n], all: c.Nodes(), writer: map[uint64]string{}}
}

func (h *chaos) node() string { return h.all[h.r.IntN(len(h.all))] }

func (h *chaos) step() {
	c, r := h.c, h.r
	switch k := r.IntN(20); {
	case k < 9:
		to := c.Primary()
		if r.IntN(3) == 0 {
			to = h.node() // a client with an old idea of who the primary is
		}
		for i := r.IntN(4); i >= 0; i-- {
			// Values of one size: a missing record then leaves no gap in the LSNs.
			h.writes = append(h.writes, c.WriteTo(to, fmt.Sprintf("k%04d", len(h.writes)), "v", Modes[r.IntN(3)], nil))
		}
	case k < 11:
		c.Heal()
	case k < 12:
		_ = c.Partition(h.node())
	case k < 13:
		_ = c.Pause(h.node(), time.Duration(r.IntN(400))*time.Millisecond)
	case k < 14:
		_ = c.SetApplyDelay(h.node(), time.Duration(r.IntN(3)*r.IntN(60))*time.Millisecond)
	case k < 17:
		_ = c.Restart(h.node())
	case k < 19:
		_ = c.Crash(c.Primary())
	default:
		_ = c.Crash(h.node())
	}
}

// events runs the next n events one by one, so that a fault can hit
// between any two of them.
func (h *chaos) events(n int) {
	for ; n > 0; n-- {
		h.c.Do(func(s *Sched) {
			if at, ok := s.Next(); ok {
				s.RunUntil(at)
			}
		})
	}
}

func (h *chaos) check() error {
	c := h.c
	c.mu.Lock()
	defer c.mu.Unlock()
	view := c.StatusLocked()
	writable := ""
	for _, st := range view {
		if !st.Writable {
			continue
		}
		if w := h.writer[st.Epoch]; writable != "" || (w != "" && w != st.ID) {
			return fmt.Errorf("%s accepts writes in epoch %d, and so does %s%s", st.ID, st.Epoch, writable, w)
		}
		writable, h.writer[st.Epoch] = st.ID, st.ID
	}
	p := c.nodes[c.coord.holder]
	if !p.up || p.role != RolePrimary {
		return nil
	}
	for _, cm := range h.writes {
		if v, ok := p.eng.Get(cm.Key); cm.resolved && cm.Err == nil && cm.Mode == Quorum && (!ok || v.LSN != cm.LSN || v.Epoch != cm.Epoch) {
			return fmt.Errorf("quorum write %s (epoch %d) is not on %s, the primary of epoch %d", cm.Key, cm.Epoch, p.id, p.epoch)
		}
	}
	for _, st := range view {
		n := c.nodes[st.ID]
		if st.LagBytes != 0 || !st.Up {
			continue
		}
		if len(n.eng.data) != len(p.eng.data) {
			return fmt.Errorf("%s has lag 0 and %d rows, the primary %s %d", st.ID, len(n.eng.data), p.id, len(p.eng.data))
		}
		for k, v := range p.eng.data {
			if n.eng.data[k] != v {
				return fmt.Errorf("%s has lag 0 and %s = %+v, the primary %s %+v", st.ID, k, n.eng.data[k], p.id, v)
			}
		}
	}
	return nil
}

func (h *chaos) run() error {
	for i := 60 + h.r.IntN(100); i > 0; i-- {
		h.step()
		if h.r.IntN(2) == 0 {
			h.events(h.r.IntN(12))
		} else {
			h.c.RunFor(time.Duration(h.r.IntN(150)) * time.Millisecond)
		}
		if err := h.check(); err != nil {
			return err
		}
	}
	// The network heals and a random majority of the members is up.
	up := map[string]bool{}
	for _, i := range h.r.Perm(len(h.members))[:len(h.members)/2+1] {
		up[h.members[i]] = true
	}
	h.c.Heal()
	for _, id := range h.all {
		_ = h.c.SetApplyDelay(id, 0)
		if up[id] {
			_ = h.c.Restart(id)
		} else {
			_ = h.c.Crash(id)
		}
	}
	for _, all := range []bool{false, true} {
		if all {
			for _, id := range h.all {
				_ = h.c.Restart(id)
			}
		}
		h.c.RunFor(3 * time.Second)
		cm := h.c.WriteTo(h.c.Primary(), fmt.Sprintf("back:%v", all), "v", Quorum, nil)
		h.c.RunFor(time.Second)
		if !cm.Resolved() || cm.Err != nil {
			return fmt.Errorf("a majority (%v, all: %v) is up, but a quorum write fails: %v", up, all, cm.Err)
		}
		if err := h.check(); err != nil {
			return err
		}
	}
	for _, st := range h.c.Status() {
		if st.LagBytes != 0 {
			return fmt.Errorf("%s never caught up: %+v", st.ID, st)
		}
	}
	for _, cm := range h.writes {
		v, ok := h.c.Value(h.c.Primary(), cm.Key)
		if there := ok && v.LSN == cm.LSN && v.Epoch == cm.Epoch; !cm.Resolved() || (cm.Err == nil && there == h.c.IsLost(cm)) {
			return fmt.Errorf("%s: resolved %v, on the primary %v, IsLost %v", cm.Key, cm.Resolved(), there, h.c.IsLost(cm))
		}
	}
	return nil
}

func TestRandomFaultsNeverLoseAQuorumWriteOrLeaveTwoVersions(t *testing.T) {
	var st Stats
	for seed := uint64(0); seed < 250; seed++ {
		h := newChaos(seed)
		if err := h.run(); err != nil {
			t.Fatalf("seed %d: %v", seed, err)
		}
		s := h.c.Stats()
		st.Failovers += s.Failovers
		st.Rewinds += s.Rewinds
		st.CatchupsSnapshot += s.CatchupsSnapshot
	}
	// The search must reach the interesting places.
	if st.Failovers < 500 || st.Rewinds < 50 || st.CatchupsSnapshot < 100 {
		t.Fatalf("too tame: %+v", st)
	}
}

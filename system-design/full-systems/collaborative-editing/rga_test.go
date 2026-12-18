// Unit tests for the RGA sequence CRDT: random concurrent edits from many
// replicas, delivered in random order with duplicates, must converge;
// words typed concurrently at the same spot must not interleave; safe
// garbage collection must never change the outcome.
//
// Author: Animesh Kumar Dubey
package collab

import (
	"fmt"
	"math/rand"
	"strings"
	"testing"
)

type crdtMsg struct {
	to   int
	op   *CRDTOp
	from string
	vv   map[string]int
}

type crdtNet struct {
	reps  []*Replica
	queue []crdtMsg
}

func newCRDTNet(n int) *crdtNet {
	var sites []string
	for i := 0; i < n; i++ {
		sites = append(sites, fmt.Sprintf("s%d", i))
	}
	net := &crdtNet{}
	for _, s := range sites {
		net.reps = append(net.reps, NewReplica(s, sites...))
	}
	return net
}

func (n *crdtNet) broadcast(from int, op CRDTOp) {
	for to := range n.reps {
		if to != from {
			o := op
			n.queue = append(n.queue, crdtMsg{to: to, op: &o})
		}
	}
}

func (n *crdtNet) reportVV(from int) {
	for to := range n.reps {
		if to != from {
			n.queue = append(n.queue, crdtMsg{to: to, from: n.reps[from].Site, vv: n.reps[from].VV()})
		}
	}
}

// deliver hands one random message to its replica; with dupRate it also
// leaves a copy behind (a duplicate delivery later).
func (n *crdtNet) deliver(rng *rand.Rand, dupRate float64) {
	i := rng.Intn(len(n.queue))
	m := n.queue[i]
	if rng.Float64() >= dupRate {
		n.queue = append(n.queue[:i], n.queue[i+1:]...)
	}
	if m.op != nil {
		n.reps[m.to].Receive(*m.op)
	} else {
		n.reps[m.to].ObserveVV(m.from, m.vv)
	}
}

func (n *crdtNet) randomEdit(rng *rand.Rand, i int) {
	r := n.reps[i]
	if r.Len() > 0 && rng.Intn(3) == 0 {
		op, _ := r.Delete(rng.Intn(r.Len()))
		n.broadcast(i, op)
		return
	}
	op, _ := r.Insert(rng.Intn(r.Len()+1), rune('a'+rng.Intn(26)))
	n.broadcast(i, op)
}

func TestRGAConvergesUnderRandomDeliveryAndDuplicates(t *testing.T) {
	for seed := int64(1); seed <= 40; seed++ {
		rng := rand.New(rand.NewSource(seed))
		net := newCRDTNet(2 + rng.Intn(7))
		for k := 0; k < 400; k++ {
			if len(net.queue) == 0 || rng.Intn(3) == 0 {
				net.randomEdit(rng, rng.Intn(len(net.reps)))
			} else {
				net.deliver(rng, 0.1)
			}
		}
		for len(net.queue) > 0 {
			net.deliver(rng, 0.05)
		}
		want := net.reps[0].Text()
		for _, r := range net.reps {
			if r.Text() != want || r.Pending() != 0 {
				t.Fatalf("seed %d: %s has %q (pending %d), %s has %q", seed, r.Site, r.Text(), r.Pending(), net.reps[0].Site, want)
			}
		}
	}
}

func TestRGAAllDeliveryOrdersOfThreeConcurrentInserts(t *testing.T) {
	// Three sites type at the same position of "ab"; every order of
	// delivery gives the same text.
	base := NewReplica("base")
	var seed []CRDTOp
	ops, _ := base.InsertString(0, "ab")
	seed = append(seed, ops...)
	var conc []CRDTOp
	for _, s := range []string{"x", "y", "z"} {
		r := NewReplica(s)
		for _, o := range seed {
			r.Receive(o)
		}
		o, _ := r.Insert(1, rune(s[0]))
		conc = append(conc, o)
	}
	perms := [][]int{{0, 1, 2}, {0, 2, 1}, {1, 0, 2}, {1, 2, 0}, {2, 0, 1}, {2, 1, 0}}
	var first string
	for _, p := range perms {
		r := NewReplica("reader")
		for _, o := range seed {
			r.Receive(o)
		}
		for _, i := range p {
			r.Receive(conc[i])
		}
		if first == "" {
			first = r.Text()
		}
		if r.Text() != first {
			t.Fatalf("order %v gives %q, first gave %q", p, r.Text(), first)
		}
	}
	if first != "azyxb" {
		t.Fatalf("got %q (same clock: larger site id first)", first)
	}
}

func TestRGAConcurrentWordsDoNotInterleave(t *testing.T) {
	for seed := int64(1); seed <= 20; seed++ {
		rng := rand.New(rand.NewSource(seed))
		net := newCRDTNet(4)
		words := []string{"alpha", "BRAVO", "charlie", "DELTA"}
		// Everyone types a word at position 0 of the empty document, one
		// character after another, while messages fly in random order.
		pos := make([]int, 4)
		left := 0
		for _, w := range words {
			left += len(w)
		}
		for left > 0 || len(net.queue) > 0 {
			if left > 0 && (len(net.queue) == 0 || rng.Intn(2) == 0) {
				i := rng.Intn(4)
				if pos[i] == len(words[i]) {
					continue
				}
				r := net.reps[i]
				at := 0
				if pos[i] > 0 {
					prev, _ := r.IndexOf(lastTyped[i])
					at = prev + 1
				}
				op, _ := r.Insert(at, rune(words[i][pos[i]]))
				lastTyped[i] = op.ID
				net.broadcast(i, op)
				pos[i]++
				left--
			} else {
				net.deliver(rng, 0)
			}
		}
		text := net.reps[0].Text()
		for _, w := range words {
			if !strings.Contains(text, w) {
				t.Fatalf("seed %d: %q interleaved in %q", seed, w, text)
			}
		}
	}
}

var lastTyped = make([]ID, 4)

func TestSafeGCNeverChangesTheOutcome(t *testing.T) {
	for seed := int64(1); seed <= 25; seed++ {
		rng := rand.New(rand.NewSource(seed))
		withGC, noGC := newCRDTNet(4), newCRDTNet(4)
		// Same edits and same delivery schedule on both networks.
		for k := 0; k < 600; k++ {
			choice := rng.Intn(10)
			r := rng.Int63()
			for _, net := range []*crdtNet{withGC, noGC} {
				local := rand.New(rand.NewSource(r))
				switch {
				case choice < 3 || len(net.queue) == 0:
					net.randomEdit(local, local.Intn(4))
				case choice == 3:
					net.reportVV(local.Intn(4))
				default:
					net.deliver(local, 0)
				}
			}
			if k%25 == 0 {
				for _, rep := range withGC.reps {
					rep.GC(GCSafe)
				}
			}
		}
		for _, net := range []*crdtNet{withGC, noGC} {
			for len(net.queue) > 0 {
				net.deliver(rng, 0)
			}
		}
		for i := range withGC.reps {
			if withGC.reps[i].Text() != noGC.reps[i].Text() || withGC.reps[i].Text() != withGC.reps[0].Text() {
				t.Fatalf("seed %d: GC changed replica %d: %q vs %q", seed, i, withGC.reps[i].Text(), noGC.reps[i].Text())
			}
		}
	}
}

func TestGCAtQuiescenceDropsEveryTombstone(t *testing.T) {
	net := newCRDTNet(3)
	rng := rand.New(rand.NewSource(3))
	for k := 0; k < 300; k++ {
		net.randomEdit(rng, rng.Intn(3))
	}
	for len(net.queue) > 0 {
		net.deliver(rng, 0)
	}
	for i := range net.reps {
		net.reportVV(i)
	}
	for len(net.queue) > 0 {
		net.deliver(rng, 0)
	}
	for _, r := range net.reps {
		before := r.Tombstones()
		if before == 0 {
			t.Fatal("no tombstones to collect")
		}
		if got := r.GC(GCSafe); got != before || r.Tombstones() != 0 {
			t.Fatalf("%s collected %d of %d", r.Site, got, before)
		}
	}
}

func TestFootprintRunsAreSmallerThanNaive(t *testing.T) {
	r := NewReplica("a")
	r.InsertString(0, strings.Repeat("hello world ", 20))
	f := r.Footprint()
	if f.Runs != 1 || f.RunBytes >= f.NaiveBytes || f.TextBytes != 240 {
		t.Fatalf("%+v", f)
	}
}

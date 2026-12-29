// Unit tests for the OT client state machine and per-user undo: many
// clients editing at once with random delivery timing must all end with
// the server's text.
//
// Author: Animesh Kumar Dubey
package collab

import (
	"errors"
	"fmt"
	"math/rand"
	"strings"
	"testing"
	"time"
)

type otHarness struct {
	t       *testing.T
	doc     *Document
	clients []*Client
	up      [][]*Outgoing // per client, FIFO to the server
	down    []int         // per client, next server revision to deliver
}

func newOTHarness(t *testing.T, n int, text string) *otHarness {
	h := &otHarness{t: t, doc: NewDocument("d", 0, text), up: make([][]*Outgoing, n), down: make([]int, n)}
	for i := 0; i < n; i++ {
		h.clients = append(h.clients, NewClient(fmt.Sprintf("c%d", i), 0, text))
	}
	return h
}

func (h *otHarness) send(i int, o *Outgoing) {
	if o != nil {
		h.up[i] = append(h.up[i], o)
	}
}

// step delivers one random message (an upload to the server or the next
// server operation to one client). It returns false when nothing is left.
func (h *otHarness) step(rng *rand.Rand) bool {
	var choices []func()
	for i := range h.clients {
		i := i
		if len(h.up[i]) > 0 {
			choices = append(choices, func() {
				o := h.up[i][0]
				h.up[i] = h.up[i][1:]
				if _, _, err := h.doc.Submit(o.Client, "u", o.Seq, o.BaseRev, o.Op, Epoch, nil); err != nil {
					h.t.Fatal(err)
				}
			})
		}
		if h.down[i] < h.doc.Rev() {
			choices = append(choices, func() {
				es, _ := h.doc.Since(h.down[i])
				e := es[0]
				out, err := h.clients[i].Receive(e.Rev, e.Client, e.Seq, e.Op)
				if err != nil {
					h.t.Fatal(err)
				}
				h.down[i] = e.Rev
				h.send(i, out)
			})
		}
	}
	if len(choices) == 0 {
		return false
	}
	choices[rng.Intn(len(choices))]()
	return true
}

func TestClientsConvergeUnderRandomDelivery(t *testing.T) {
	for seed := int64(1); seed <= 30; seed++ {
		rng := rand.New(rand.NewSource(seed))
		h := newOTHarness(t, 2+rng.Intn(5), "the quick brown fox")
		for k := 0; k < 300; k++ {
			if rng.Intn(3) == 0 {
				i := rng.Intn(len(h.clients))
				c := h.clients[i]
				out, err := c.Local(RandomOp(rng, len(c.Text)))
				if err != nil {
					t.Fatal(err)
				}
				h.send(i, out)
			} else {
				h.step(rng)
			}
		}
		for h.step(rng) {
		}
		for _, c := range h.clients {
			if string(c.Text) != h.doc.Text() || c.State() != Synchronized {
				t.Fatalf("seed %d: %s has %q (%s), server %q", seed, c.ID, string(c.Text), c.State(), h.doc.Text())
			}
		}
	}
}

func TestClientStateMachine(t *testing.T) {
	c := NewClient("a", 0, "abc")
	o1, _ := c.Local(InsertAt(3, 3, "d"))
	if o1 == nil || c.State() != AwaitingConfirm {
		t.Fatal("first op not sent")
	}
	if o, _ := c.Local(InsertAt(4, 4, "e")); o != nil || c.State() != AwaitingWithBuffer {
		t.Fatal("second op not buffered")
	}
	c.Local(InsertAt(5, 5, "f"))
	// Someone else's op at revision 1 arrives first.
	if _, err := c.Receive(1, "b", 1, InsertAt(3, 0, "X")); err != nil {
		t.Fatal(err)
	}
	if string(c.Text) != "Xabcdef" {
		t.Fatalf("text %q", string(c.Text))
	}
	next, _ := c.Receive(2, "a", o1.Seq, InsertAt(4, 4, "d"))
	if next == nil || next.BaseRev != 2 || next.Op.String() != `[5 "ef"]` || c.State() != AwaitingConfirm {
		t.Fatalf("after ack: %+v %s", next, c.State())
	}
	if _, err := c.Receive(4, "b", 2, Op{}); err == nil {
		t.Fatal("revision gap accepted")
	}
}

func TestUndoIsPerUser(t *testing.T) {
	doc := NewDocument("d", 0, "")
	alice, bob := NewClient("alice", 0, ""), NewClient("bob", 0, "")
	sync := func(c *Client) {
		for {
			es, _ := doc.Since(c.Rev)
			if len(es) == 0 {
				return
			}
			out, err := c.Receive(es[0].Rev, es[0].Client, es[0].Seq, es[0].Op)
			if err != nil {
				t.Fatal(err)
			}
			if out != nil {
				doc.Submit(out.Client, "", out.Seq, out.BaseRev, out.Op, time.Time{}, nil)
			}
		}
	}
	submit := func(o *Outgoing) {
		if o != nil {
			doc.Submit(o.Client, "", o.Seq, o.BaseRev, o.Op, time.Time{}, nil)
		}
	}
	o, _ := alice.Local(InsertAt(0, 0, "Hello"))
	submit(o)
	sync(alice)
	sync(bob)
	o, _ = bob.Local(InsertAt(5, 5, " world"))
	submit(o)
	sync(bob)
	sync(alice)
	o, _ = alice.Undo()
	submit(o)
	sync(alice)
	sync(bob)
	if doc.Text() != " world" || string(bob.Text) != " world" || string(alice.Text) != " world" {
		t.Fatalf("undo removed the wrong text: %q", doc.Text())
	}
	o, _ = alice.Redo()
	submit(o)
	sync(alice)
	sync(bob)
	if doc.Text() != "Hello world" {
		t.Fatalf("redo: %q", doc.Text())
	}
}

func TestRebaseAfterTooOldKeepsOfflineWork(t *testing.T) {
	doc := NewDocument("d", 0, "the quick brown fox")
	alice := NewClient("alice", 0, "the quick brown fox")
	// Alice goes offline and types at both ends.
	first, _ := alice.Local(InsertAt(19, 19, " jumps"))
	alice.Local(InsertAt(25, 0, ">> "))
	// Meanwhile bob rewrites the middle many times, and the server compacts.
	text := []rune(doc.Text())
	for i := 1; i <= 30; i++ {
		op := InsertAt(len(text), 4, "x")
		if _, _, err := doc.Submit("bob", "bob", i, i-1, op, Epoch, nil); err != nil {
			t.Fatal(err)
		}
		text, _ = ApplyRunes(text, op)
	}
	doc.TrimHistory(20)
	if _, _, err := doc.Submit(first.Client, "alice", first.Seq, first.BaseRev, first.Op, Epoch, nil); !errors.Is(err, ErrTooOld) {
		t.Fatalf("want too old, got %v", err)
	}
	out, err := alice.Rebase(doc.Rev(), doc.Text())
	if err != nil || out == nil || out.Seq != first.Seq {
		t.Fatalf("rebase: %+v %v", out, err)
	}
	if _, _, err := doc.Submit(out.Client, "alice", out.Seq, out.BaseRev, out.Op, Epoch, nil); err != nil {
		t.Fatal(err)
	}
	want := ">> the " + strings.Repeat("x", 30) + "quick brown fox jumps"
	if doc.Text() != want || string(alice.Text) != want {
		t.Fatalf("server %q, alice %q", doc.Text(), string(alice.Text))
	}
}

// Package scenarios holds the deterministic scripts behind the worked
// examples and the regression golden files. cmd/golden writes their output
// to tests/regression/golden, cmd/demo prints it, and the regression tests
// run them again and compare, so the three can never drift apart.
//
// Every scenario runs the real code of the lesson (Transform, Client,
// Document, Replica, Store, Node, Cluster, Placement, Presence) on a
// ManualClock with seeded random sources.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"fmt"
	"math/rand"
	"strings"

	collab "tutorials/system-design/full-systems/collaborative-editing"
	"tutorials/system-design/full-systems/collaborative-editing/internal/sim"
)

// Golden maps a golden-file name (without .json) to the value stored in it.
type Golden map[string]any

// Examples are the worked examples, in README order.
var Examples = []string{"ot_transform", "crdt_rga", "sessions_offline_undo", "persistence_history", "failover_partition", "scale_viral_doc"}

// All runs every scenario, the simulations included.
func All() Golden {
	g := Golden{
		"ot_transform":          OTTransform(),
		"crdt_rga":              CRDTRGA(),
		"sessions_offline_undo": SessionsOfflineUndo(),
		"persistence_history":   PersistenceHistory(),
		"failover_partition":    FailoverPartition(),
		"scale_viral_doc":       ScaleViralDoc(),
	}
	for k, v := range Simulations() {
		g[k] = v
	}
	return g
}

// Simulations runs the three load-test simulations.
func Simulations() Golden {
	w := sim.DefaultViralWorkload()
	viral, err := sim.RunViralAll(w, sim.ViralComparison())
	if err != nil {
		panic(err)
	}
	cmp, err := sim.RunCompareAll()
	if err != nil {
		panic(err)
	}
	pw := sim.DefaultPlacementWorkload()
	return Golden{
		"load_test_simulation":  map[string]any{"workload": w, "results": viral},
		"placement_simulation":  map[string]any{"workload": pw, "results": sim.RunPlacementAll(pw)},
		"ot_vs_crdt_simulation": map[string]any{"traces": sim.CompareConfigs(), "results": cmp},
	}
}

func must[T any](v T, err error) T {
	if err != nil {
		panic(err)
	}
	return v
}

// ---------------------------------------------------------------------------
// 1. OT: transform, TP1, the divergence bug, the client state machine.

// sites applies a against b both ways and returns the two texts.
func sites(doc string, a, b collab.Op, tf collab.TransformFunc) (string, string) {
	a2, b2 := must2(tf(a, b))
	siteA := must(collab.Apply(must(collab.Apply(doc, a)), b2))
	siteB := must(collab.Apply(must(collab.Apply(doc, b)), a2))
	return siteA, siteB
}

func must2(a, b collab.Op, err error) (collab.Op, collab.Op) {
	if err != nil {
		panic(err)
	}
	return a, b
}

type pairResult struct {
	Case        string `json:"case"`
	Doc         string `json:"doc"`
	Alice       string `json:"alice_op"`
	Bob         string `json:"bob_op"`
	AliceSite   string `json:"alice_site"`
	BobSite     string `json:"bob_site"`
	Converged   bool   `json:"converged"`
	AliceAfter  string `json:"alice_op_after_transform"`
	Transformed string `json:"bob_op_after_transform"`
}

func pair(name, doc string, a, b collab.Op, tf collab.TransformFunc) pairResult {
	sa, sb := sites(doc, a, b, tf)
	a2, b2 := must2(tf(a, b))
	return pairResult{Case: name, Doc: doc, Alice: a.String(), Bob: b.String(), AliceSite: sa, BobSite: sb, Converged: sa == sb,
		AliceAfter: a2.String(), Transformed: b2.String()}
}

type traceStep struct {
	Step  string `json:"step"`
	State string `json:"state,omitempty"`
	Text  string `json:"text"`
	Sent  string `json:"sent,omitempty"`
}

// otNet is a central server and n clients with random delivery timing:
// uploads are FIFO per client, each client reads the server's ordered
// stream at its own pace.
type otNet struct {
	doc     *collab.Document
	clients []*collab.Client
	up      [][]*collab.Outgoing
	down    []int
}

func newOTNet(n int, text string) *otNet {
	net := &otNet{doc: collab.NewDocument("d", 0, text), up: make([][]*collab.Outgoing, n), down: make([]int, n)}
	for i := 0; i < n; i++ {
		c := collab.NewClient(fmt.Sprintf("c%d", i), 0, text)
		c.UndoLimit = 0
		net.clients = append(net.clients, c)
	}
	return net
}

func (n *otNet) send(i int, o *collab.Outgoing) {
	if o != nil {
		n.up[i] = append(n.up[i], o)
	}
}

func (n *otNet) step(rng *rand.Rand) bool {
	var choices []func()
	for i := range n.clients {
		i := i
		if len(n.up[i]) > 0 {
			choices = append(choices, func() {
				o := n.up[i][0]
				n.up[i] = n.up[i][1:]
				must3(n.doc.Submit(o.Client, "u", o.Seq, o.BaseRev, o.Op, collab.Epoch, nil))
			})
		}
		if n.down[i] < n.doc.Rev() {
			choices = append(choices, func() {
				e := must(n.doc.Since(n.down[i]))[0]
				n.send(i, must(n.clients[i].Receive(e.Rev, e.Client, e.Seq, e.Op)))
				n.down[i] = e.Rev
			})
		}
	}
	if len(choices) == 0 {
		return false
	}
	choices[rng.Intn(len(choices))]()
	return true
}

func must3[A, B any](a A, b B, err error) (A, B) {
	if err != nil {
		panic(err)
	}
	return a, b
}

// OTTransform is worked example 1.
func OTTransform() map[string]any {
	ins := func(n, p int, s string) collab.Op { return collab.InsertAt(n, p, s) }
	pairs := []pairResult{
		pair("both insert at the same place (tie)", "abc", ins(3, 1, "X"), ins(3, 1, "Y"), collab.Transform),
		pair("same tie, broken transform", "abc", ins(3, 1, "X"), ins(3, 1, "Y"), collab.TransformBroken),
		pair("insert inside a deleted range", "abcd", collab.DeleteAt(4, 1, 2), ins(4, 2, "Y"), collab.Transform),
		pair("both delete overlapping ranges", "abcdef", collab.DeleteAt(6, 1, 3), collab.DeleteAt(6, 2, 3), collab.Transform),
	}

	tp1 := func(tf collab.TransformFunc) map[string]any {
		rng := rand.New(rand.NewSource(1))
		fails, first, err := collab.CheckTP1(rng, 20000, 12, tf)
		if err != nil {
			panic(err)
		}
		out := map[string]any{"random_pairs": 20000, "max_doc_chars": 12, "diverged": fails}
		if first != nil {
			out["first_counterexample"] = first
		}
		return out
	}

	// The client state machine: three keystrokes while one is in flight.
	c := collab.NewClient("alice", 0, "abc")
	var trace []traceStep
	rec := func(step string, o *collab.Outgoing) {
		s := traceStep{Step: step, State: string(c.State()), Text: string(c.Text)}
		if o != nil {
			s.Sent = fmt.Sprintf("seq %d on rev %d: %s", o.Seq, o.BaseRev, o.Op)
		}
		trace = append(trace, s)
	}
	o1 := must(c.Local(ins(3, 3, "d")))
	rec("alice types d", o1)
	rec("alice types e", must(c.Local(ins(4, 4, "e"))))
	rec("alice types f", must(c.Local(ins(5, 5, "f"))))
	rec("bob's X at 0 arrives as rev 1", must(c.Receive(1, "bob", 1, ins(3, 0, "X"))))
	rec("alice's d comes back as rev 2 (the ack)", must(c.Receive(2, "alice", o1.Seq, ins(4, 4, "d"))))
	rec("ack of ef as rev 3", must(c.Receive(3, "alice", o1.Seq+1, ins(5, 5, "ef"))))

	// Random concurrent editing through the real server and clients.
	converged, transforms, ops := 0, 0, 0
	const seeds = 30
	for seed := int64(1); seed <= seeds; seed++ {
		rng := rand.New(rand.NewSource(seed))
		net := newOTNet(4, "shared")
		edits := 0
		for edits < 120 || net.step(rng) {
			if edits < 120 && rng.Intn(3) == 0 {
				i := rng.Intn(4)
				net.send(i, must(net.clients[i].Local(collab.RandomOp(rng, len(net.clients[i].Text)))))
				edits++
				continue
			}
			net.step(rng)
		}
		ok := true
		for _, cl := range net.clients {
			ok = ok && string(cl.Text) == net.doc.Text() && cl.State() == collab.Synchronized
			transforms += cl.Transforms
		}
		if ok {
			converged++
		}
		transforms += net.doc.Transforms
		ops += net.doc.Rev()
	}

	return map[string]any{
		"pairs":                       pairs,
		"tp1_correct_transform":       tp1(collab.Transform),
		"tp1_broken_transform":        tp1(collab.TransformBroken),
		"client_state_machine":        trace,
		"random_editing_4_clients":    map[string]any{"seeds": seeds, "edits_per_seed": 120, "converged_seeds": converged, "server_revisions": ops, "transforms_total": transforms},
		"why_the_broken_one_diverges": "on a tie each side lets the other's insert go first, so each site ends with a different order",
	}
}

// ---------------------------------------------------------------------------
// 2. The RGA sequence CRDT.

type crdtMsg struct {
	to   int
	op   *collab.CRDTOp
	from string
	vv   map[string]int
}

type crdtNet struct {
	reps  []*collab.Replica
	queue []crdtMsg
	dups  int
}

func newCRDTNet(sites ...string) *crdtNet {
	net := &crdtNet{}
	for _, s := range sites {
		net.reps = append(net.reps, collab.NewReplica(s, sites...))
	}
	return net
}

func (n *crdtNet) broadcast(from int, op collab.CRDTOp) {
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

func (n *crdtNet) deliver(rng *rand.Rand, dupRate float64) {
	i := rng.Intn(len(n.queue))
	m := n.queue[i]
	if rng.Float64() >= dupRate {
		n.queue = append(n.queue[:i], n.queue[i+1:]...)
	} else {
		n.dups++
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
		n.broadcast(i, must(r.Delete(rng.Intn(r.Len()))))
		return
	}
	n.broadcast(i, must(r.Insert(rng.Intn(r.Len()+1), rune('a'+rng.Intn(26)))))
}

func siteNames(n int) []string {
	out := make([]string, n)
	for i := range out {
		out[i] = fmt.Sprintf("s%d", i)
	}
	return out
}

// GCScript is the scripted tombstone garbage collection case.
type GCScript struct {
	Mode       string            `json:"mode"`
	UInFlight  bool              `json:"bobs_u_in_flight_to_alice_during_gc"`
	PurgedAtA  int               `json:"tombstones_purged_at_alice"`
	Texts      map[string]string `json:"final_texts"`
	PendingA   int               `json:"ops_stuck_in_alices_buffer"`
	Converged  bool              `json:"converged"`
	PurgedLate int               `json:"purged_once_everything_is_stable"`
}

// RunGCScript plays the script: alice (A) types "xtz", everyone gets it;
// bob (B) appends "1234" and then types u right after t; alice deletes t;
// every replica reports a version vector that includes the delete; alice
// runs GC; carol (C), who has not seen u yet, types c right after x.
// The IDs line up as t < c < u, which is exactly when a purged tombstone
// changes where c lands.
func RunGCScript(mode collab.GCMode, uInFlight bool) GCScript {
	A, B, C := collab.NewReplica("A", "A", "B", "C"), collab.NewReplica("B", "A", "B", "C"), collab.NewReplica("C", "A", "B", "C")
	to := func(op collab.CRDTOp, rs ...*collab.Replica) {
		for _, r := range rs {
			r.Receive(op)
		}
	}
	for _, op := range must(A.InsertString(0, "xtz")) {
		to(op, B, C)
	}
	var fromB []collab.CRDTOp
	fromB = append(fromB, must(B.InsertString(3, "1234"))...)
	u := must(B.Insert(2, 'u')) // after t
	fromB = append(fromB, u)
	del := must(A.Delete(1)) // t
	to(del, B, C)
	if !uInFlight {
		to2 := func(ops []collab.CRDTOp, r *collab.Replica) {
			for _, op := range ops {
				r.Receive(op)
			}
		}
		to2(fromB, A)
	} else {
		for _, op := range fromB[:len(fromB)-1] {
			A.Receive(op)
		}
	}
	A.ObserveVV("B", B.VV())
	A.ObserveVV("C", C.VV())
	res := GCScript{Mode: string(mode), UInFlight: uInFlight}
	res.PurgedAtA = A.GC(mode)
	c := must(C.Insert(1, 'c')) // after x
	to(c, A, B)
	for _, op := range fromB {
		A.Receive(op)
		C.Receive(op)
	}
	res.Texts = map[string]string{"alice": A.Text(), "bob": B.Text(), "carol": C.Text()}
	res.PendingA = A.Pending()
	res.Converged = A.Text() == B.Text() && B.Text() == C.Text() && res.PendingA == 0
	// Everyone reports again; now every op is stable everywhere.
	for _, r := range []*collab.Replica{A, B, C} {
		for _, o := range []*collab.Replica{A, B, C} {
			if o != r {
				r.ObserveVV(o.Site, o.VV())
			}
		}
	}
	if res.Converged {
		res.PurgedLate = A.GC(mode) + B.GC(mode) + C.GC(mode)
	}
	return res
}

// CRDTRGA is worked example 2.
func CRDTRGA() map[string]any {
	// Three concurrent inserts at the same spot, every delivery order.
	base := collab.NewReplica("base")
	seed := must(base.InsertString(0, "ab"))
	var conc []collab.CRDTOp
	for _, s := range []string{"x", "y", "z"} {
		r := collab.NewReplica(s)
		for _, o := range seed {
			r.Receive(o)
		}
		conc = append(conc, must(r.Insert(1, rune(s[0]))))
	}
	orders := map[string]string{}
	for _, p := range [][]int{{0, 1, 2}, {0, 2, 1}, {1, 0, 2}, {1, 2, 0}, {2, 0, 1}, {2, 1, 0}} {
		r := collab.NewReplica("reader")
		for _, o := range seed {
			r.Receive(o)
		}
		name := ""
		for _, i := range p {
			r.Receive(conc[i])
			name += string(rune('x' + i))
		}
		orders[name] = r.Text()
	}

	// Random concurrent edits, random delivery, duplicates.
	converged, integrated, dups, maxPending := 0, 0, 0, 0
	const seeds = 40
	for s := int64(1); s <= seeds; s++ {
		rng := rand.New(rand.NewSource(s))
		net := newCRDTNet(siteNames(5)...)
		for k := 0; k < 400; k++ {
			if len(net.queue) == 0 || rng.Intn(3) == 0 {
				net.randomEdit(rng, rng.Intn(5))
			} else {
				net.deliver(rng, 0.1)
			}
			for _, r := range net.reps {
				if r.Pending() > maxPending {
					maxPending = r.Pending()
				}
			}
		}
		for len(net.queue) > 0 {
			net.deliver(rng, 0.05)
		}
		ok := true
		for _, r := range net.reps {
			ok = ok && r.Text() == net.reps[0].Text() && r.Pending() == 0
			integrated += r.Elements()
		}
		if ok {
			converged++
		}
		dups += net.dups
	}

	// Intention: four people type a word at the same spot at once.
	words := []string{"alpha", "BRAVO", "charlie", "DELTA"}
	interleaved, sample := 0, ""
	for s := int64(1); s <= 20; s++ {
		rng := rand.New(rand.NewSource(s))
		net := newCRDTNet(siteNames(4)...)
		pos, last := make([]int, 4), make([]collab.ID, 4)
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
				at := 0
				if pos[i] > 0 {
					p, _ := net.reps[i].IndexOf(last[i])
					at = p + 1
				}
				op := must(net.reps[i].Insert(at, rune(words[i][pos[i]])))
				last[i] = op.ID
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
				interleaved++
				break
			}
		}
		if s == 1 {
			sample = text
		}
	}

	// Metadata: one person writes 2,000 characters, deleting 20% as they go.
	rng := rand.New(rand.NewSource(5))
	r := collab.NewReplica("w")
	for r.Len() < 2000 {
		if r.Len() > 0 && rng.Intn(5) == 0 {
			must(r.Delete(r.Len() - 1))
			continue
		}
		pos := r.Len()
		if rng.Intn(10) == 0 {
			pos = rng.Intn(r.Len() + 1)
		}
		must(r.Insert(pos, rune('a'+rng.Intn(26))))
	}
	fp := r.Footprint()

	return map[string]any{
		"three_concurrent_inserts_into_ab": map[string]any{"delivery_orders": orders,
			"rule": "same origin: the larger ID goes first (Lamport clock, then site), so every order gives the same text"},
		"random_editing_5_replicas": map[string]any{"seeds": seeds, "steps_per_seed": 400, "duplicate_deliveries": dups,
			"converged_seeds": converged, "max_buffered_ops_seen": maxPending, "elements_total": integrated},
		"concurrent_words":              map[string]any{"words": words, "seeds": 20, "seeds_with_interleaving": interleaved, "seed_1_text": sample},
		"gc_safe_in_flight":             RunGCScript(collab.GCSafe, true),
		"gc_safe_delivered":             RunGCScript(collab.GCSafe, false),
		"gc_naive_delivered_diverges":   RunGCScript(collab.GCNaive, false),
		"gc_naive_in_flight_gets_stuck": RunGCScript(collab.GCNaive, true),
		"metadata_2000_chars": map[string]any{"footprint": fp, "in_memory_bytes_per_element": collab.NodeBytes(),
			"in_memory_bytes":              collab.NodeBytes() * (fp.Visible + fp.Tombstones),
			"naive_bytes_per_visible_char": round2(float64(fp.NaiveBytes) / float64(fp.Visible)),
			"run_bytes_per_visible_char":   round2(float64(fp.RunBytes) / float64(fp.Visible))},
	}
}

func round2(x float64) float64 {
	if x < 0 {
		return -float64(int64(-x*100+0.5)) / 100
	}
	return float64(int64(x*100+0.5)) / 100
}

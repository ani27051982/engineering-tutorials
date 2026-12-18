// OT and the RGA CRDT on the same edit traces.
//
// A trace is a list of keystrokes (type a character, backspace, or move the
// caret), each with a virtual time and a client. Positions are stored as
// random numbers and mapped onto each client's own view when the keystroke
// runs, so both systems replay exactly the same human behaviour.
//
// Both run over the same star network on a virtual clock: client i is L_i
// milliseconds from the server. In OT the server orders and transforms; in
// the CRDT it only relays. Both apply a user's own keystroke at once. What
// differs is when OTHER people see it: an OT client has one operation in
// flight and buffers the rest until the acknowledgement, a CRDT client
// sends every keystroke at once.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"container/heap"
	"encoding/json"
	"fmt"
	"math"
	"math/rand"
	"sort"

	collab "tutorials/system-design/full-systems/collaborative-editing"
)

// Keystroke is one user action.
type Keystroke struct {
	AtMs   float64 `json:"at_ms"`
	Client int     `json:"client"`
	Kind   byte    `json:"kind"` // 't' type, 'b' backspace, 'j' jump
	R      uint32  `json:"r"`    // position or character, mapped at run time
}

// TraceConfig describes a trace.
type TraceConfig struct {
	Name        string  `json:"name"`
	Clients     int     `json:"clients"`
	PerClient   int     `json:"keystrokes_per_client"`
	MeanGapMs   float64 `json:"mean_gap_ms"`
	MinLatency  float64 `json:"min_latency_ms"`
	MaxLatency  float64 `json:"max_latency_ms"`
	InitialText int     `json:"initial_chars"`
	Seed        int64   `json:"seed"`
}

// CompareConfigs are the rows of the comparison table.
func CompareConfigs() []TraceConfig {
	return []TraceConfig{
		{Name: "2 users, same office", Clients: 2, PerClient: 400, MeanGapMs: 180, MinLatency: 2, MaxLatency: 5, InitialText: 1000, Seed: 1},
		{Name: "10 users, one region", Clients: 10, PerClient: 200, MeanGapMs: 180, MinLatency: 10, MaxLatency: 60, InitialText: 1000, Seed: 2},
		{Name: "50 users, worldwide", Clients: 50, PerClient: 100, MeanGapMs: 180, MinLatency: 20, MaxLatency: 200, InitialText: 1000, Seed: 3},
	}
}

// GenerateTrace makes a deterministic trace: each client types with
// exponential gaps; 75% type, 15% backspace, 10% move the caret.
func GenerateTrace(cfg TraceConfig) ([]Keystroke, []float64) {
	rng := rand.New(rand.NewSource(cfg.Seed))
	lat := make([]float64, cfg.Clients)
	for i := range lat {
		lat[i] = math.Round(cfg.MinLatency + rng.Float64()*(cfg.MaxLatency-cfg.MinLatency))
	}
	var ks []Keystroke
	for c := 0; c < cfg.Clients; c++ {
		t := rng.Float64() * cfg.MeanGapMs
		for k := 0; k < cfg.PerClient; k++ {
			t += math.Round(rng.ExpFloat64()*cfg.MeanGapMs*10) / 10
			kind := byte('t')
			switch x := rng.Float64(); {
			case x < 0.15:
				kind = 'b'
			case x < 0.25:
				kind = 'j'
			}
			ks = append(ks, Keystroke{AtMs: t, Client: c, Kind: kind, R: rng.Uint32()})
		}
	}
	sort.SliceStable(ks, func(i, j int) bool {
		if ks[i].AtMs != ks[j].AtMs {
			return ks[i].AtMs < ks[j].AtMs
		}
		return ks[i].Client < ks[j].Client
	})
	return ks, lat
}

// event queue on a virtual clock
type event struct {
	at  float64
	seq int
	fn  func()
}

type eventQueue []*event

func (q eventQueue) Len() int { return len(q) }
func (q eventQueue) Less(i, j int) bool {
	if q[i].at != q[j].at {
		return q[i].at < q[j].at
	}
	return q[i].seq < q[j].seq
}
func (q eventQueue) Swap(i, j int) { q[i], q[j] = q[j], q[i] }
func (q *eventQueue) Push(x any)   { *q = append(*q, x.(*event)) }
func (q *eventQueue) Pop() any {
	old := *q
	e := old[len(old)-1]
	*q = old[:len(old)-1]
	return e
}

type loop struct {
	q   eventQueue
	seq int
	now float64
}

func (l *loop) at(t float64, fn func()) {
	l.seq++
	heap.Push(&l.q, &event{at: t, seq: l.seq, fn: fn})
}

func (l *loop) run() {
	for l.q.Len() > 0 {
		e := heap.Pop(&l.q).(*event)
		l.now = e.at
		e.fn()
	}
}

// Percentiles is p50/p95/p99 in milliseconds.
type Percentiles struct {
	P50 float64 `json:"p50_ms"`
	P95 float64 `json:"p95_ms"`
	P99 float64 `json:"p99_ms"`
}

func pct(samples []float64) Percentiles {
	s := append([]float64(nil), samples...)
	r := func(x float64) float64 { return math.Round(x*10) / 10 }
	return Percentiles{P50: r(collab.Percentile(s, 50)), P95: r(collab.Percentile(s, 95)), P99: r(collab.Percentile(s, 99))}
}

func round2(x float64) float64 { return math.Round(x*100) / 100 }

// CompareRow is one trace run through both systems.
type CompareRow struct {
	Trace      TraceConfig `json:"trace"`
	Keystrokes int         `json:"keystrokes"`

	OTConverged        bool        `json:"ot_converged"`
	OTOpsSent          int         `json:"ot_ops_sent"`
	OTKeysPerOp        float64     `json:"ot_keystrokes_per_op"`
	OTServerTransforms int         `json:"ot_server_transforms"`
	OTClientTransforms int         `json:"ot_client_transforms"`
	OTAckRTT           Percentiles `json:"ot_ack_round_trip"`
	OTVisible          Percentiles `json:"ot_visible_to_everyone"`
	OTUpBytesPerKey    float64     `json:"ot_upload_bytes_per_keystroke"`
	OTFinalChars       int         `json:"ot_final_chars"`
	OTStoredBytes      int         `json:"ot_document_bytes"`

	CRDTConverged     bool             `json:"crdt_converged"`
	CRDTOpsSent       int              `json:"crdt_ops_sent"`
	CRDTIntegrateStep int              `json:"crdt_integrate_steps"`
	CRDTVisible       Percentiles      `json:"crdt_visible_to_everyone"`
	CRDTUpBytesPerKey float64          `json:"crdt_upload_bytes_per_keystroke"`
	CRDTFinalChars    int              `json:"crdt_final_chars"`
	CRDTFootprint     collab.Footprint `json:"crdt_footprint"`
	CRDTTombstonePct  float64          `json:"crdt_tombstone_pct"`
	CRDTNaivePerChar  float64          `json:"crdt_naive_bytes_per_char"`
	CRDTRunPerChar    float64          `json:"crdt_run_bytes_per_char"`
	CRDTMemoryBytes   int              `json:"crdt_memory_bytes"`
	CRDTAfterGC       collab.Footprint `json:"crdt_after_gc"`
	CRDTMemoryAfterGC int              `json:"crdt_memory_bytes_after_gc"`
}

// RunCompare runs one trace through OT and through the CRDT.
func RunCompare(cfg TraceConfig) (CompareRow, error) {
	ks, lat := GenerateTrace(cfg)
	row := CompareRow{Trace: cfg, Keystrokes: len(ks)}
	init := collab.RandomText(rand.New(rand.NewSource(cfg.Seed+100)), cfg.InitialText)
	if err := runOT(cfg, ks, lat, init, &row); err != nil {
		return row, err
	}
	if err := runCRDT(cfg, ks, lat, init, &row); err != nil {
		return row, err
	}
	return row, nil
}

// RunCompareAll runs every comparison row.
func RunCompareAll() ([]CompareRow, error) {
	var out []CompareRow
	for _, c := range CompareConfigs() {
		r, err := RunCompare(c)
		if err != nil {
			return nil, fmt.Errorf("%s: %w", c.Name, err)
		}
		out = append(out, r)
	}
	return out, nil
}

type otClientSim struct {
	c       *collab.Client
	cursor  int
	outKeys []int // keystrokes in the operation in flight
	bufKeys []int // keystrokes in the buffer
	sentAt  float64
	nextRev int
}

func runOT(cfg TraceConfig, ks []Keystroke, lat []float64, init string, row *CompareRow) error {
	doc := collab.NewDocument("trace", 0, init)
	clients := make([]*otClientSim, cfg.Clients)
	for i := range clients {
		c := collab.NewClient(fmt.Sprintf("c%d", i), 0, init)
		c.UndoLimit = 0 // undo stacks off: their cost is measured separately
		clients[i] = &otClientSim{c: c, cursor: int(uint32(i*7919) % uint32(len([]rune(init))+1))}
	}
	keyAt := make([]float64, len(ks))
	keyAuthor := make([]int, len(ks))
	seenBy := make([]int, len(ks)) // how many other clients applied it
	visible := make([]float64, 0, len(ks))
	revKeys := map[int][]int{}
	var rtts []float64
	upBytes, typed := 0, 0
	var firstErr error
	fail := func(err error) {
		if firstErr == nil && err != nil {
			firstErr = err
		}
	}
	l := &loop{}

	var send func(i int, o *collab.Outgoing)
	deliver := func(i int) {
		cs := clients[i]
		for {
			es, err := doc.Since(cs.c.Rev)
			if err != nil || len(es) == 0 {
				fail(err)
				return
			}
			e := es[0]
			if e.Rev > cs.nextRev {
				return // not delivered to this client yet
			}
			mine := e.Client == cs.c.ID
			out, err := cs.c.Receive(e.Rev, e.Client, e.Seq, e.Op)
			if err != nil {
				fail(err)
				return
			}
			if mine {
				rtts = append(rtts, l.now-cs.sentAt)
				cs.outKeys, cs.bufKeys = cs.bufKeys, nil
				send(i, out)
				continue
			}
			cs.cursor = collab.TransformIndex(e.Op, cs.cursor, false)
			for _, k := range revKeys[e.Rev] {
				seenBy[k]++
				if seenBy[k] == cfg.Clients-1 {
					visible = append(visible, l.now-keyAt[k])
				}
			}
		}
	}
	send = func(i int, o *collab.Outgoing) {
		if o == nil {
			return
		}
		data, _ := json.Marshal(o)
		upBytes += len(data)
		row.OTOpsSent++
		clients[i].sentAt = l.now
		keys := clients[i].outKeys
		l.at(l.now+lat[i], func() {
			e, _, err := doc.Submit(o.Client, "", o.Seq, o.BaseRev, o.Op, collab.Epoch, nil)
			if err != nil {
				fail(err)
				return
			}
			revKeys[e.Rev] = keys
			for j := range clients {
				j := j
				rev := e.Rev
				l.at(l.now+lat[j], func() {
					if rev > clients[j].nextRev {
						clients[j].nextRev = rev
					}
					deliver(j)
				})
			}
		})
	}
	for idx, k := range ks {
		idx, k := idx, k
		keyAt[idx], keyAuthor[idx] = k.AtMs, k.Client
		l.at(k.AtMs, func() {
			cs := clients[k.Client]
			n := len(cs.c.Text)
			var op collab.Op
			switch {
			case k.Kind == 'j':
				cs.cursor = int(k.R % uint32(n+1))
				seenBy[idx] = cfg.Clients // nothing to see
				return
			case k.Kind == 'b' && cs.cursor > 0:
				op = collab.DeleteAt(n, cs.cursor-1, 1)
				cs.cursor--
			case k.Kind == 'b':
				seenBy[idx] = cfg.Clients
				return
			default:
				op = collab.InsertAt(n, cs.cursor, string(rune('a'+k.R%26)))
				cs.cursor++
			}
			typed++
			waiting := cs.c.State() != collab.Synchronized
			out, err := cs.c.Local(op)
			if err != nil {
				fail(err)
				return
			}
			if waiting {
				cs.bufKeys = append(cs.bufKeys, idx)
			} else {
				cs.outKeys = []int{idx}
			}
			send(k.Client, out)
		})
	}
	l.run()
	if firstErr != nil {
		return firstErr
	}
	row.OTConverged = true
	for _, cs := range clients {
		if string(cs.c.Text) != doc.Text() || cs.c.State() != collab.Synchronized {
			row.OTConverged = false
		}
		row.OTClientTransforms += cs.c.Transforms
	}
	row.OTServerTransforms = doc.Transforms
	row.OTKeysPerOp = round2(float64(typed) / float64(max(row.OTOpsSent, 1)))
	row.OTAckRTT = pct(rtts)
	row.OTVisible = pct(visible)
	row.OTUpBytesPerKey = round2(float64(upBytes) / float64(max(typed, 1)))
	row.OTFinalChars = doc.Len()
	row.OTStoredBytes = len(doc.Text())
	return nil
}

func runCRDT(cfg TraceConfig, ks []Keystroke, lat []float64, init string, row *CompareRow) error {
	var sites []string
	for i := 0; i < cfg.Clients; i++ {
		sites = append(sites, fmt.Sprintf("c%d", i))
	}
	seed := collab.NewReplica("seed")
	initOps, err := seed.InsertString(0, init)
	if err != nil {
		return err
	}
	members := sites // the seed is the initial snapshot, not a member
	reps := make([]*collab.Replica, cfg.Clients)
	cursors := make([]collab.ID, cfg.Clients) // id of the character left of the caret
	for i := range reps {
		reps[i] = collab.NewReplica(sites[i], members...)
		for _, o := range initOps {
			reps[i].Receive(o)
		}
		if p := int(uint32(i*7919) % uint32(len([]rune(init))+1)); p > 0 {
			cursors[i], _ = reps[i].IDAt(p - 1)
		}
	}
	caret := func(i int) int {
		if cursors[i].IsZero() {
			return 0
		}
		idx, _ := reps[i].IndexOf(cursors[i])
		r := reps[i]
		// IndexOf gives the element's own index if visible, else where it was.
		if id, err := r.IDAt(idx); err == nil && id == cursors[i] {
			return idx + 1
		}
		return idx
	}
	var visible []float64
	upBytes, typed := 0, 0
	l := &loop{}
	for _, k := range ks {
		k := k
		l.at(k.AtMs, func() {
			r := reps[k.Client]
			pos := caret(k.Client)
			var op collab.CRDTOp
			var err error
			switch {
			case k.Kind == 'j':
				p := int(k.R % uint32(r.Len()+1))
				cursors[k.Client] = collab.ID{}
				if p > 0 {
					cursors[k.Client], _ = r.IDAt(p - 1)
				}
				return
			case k.Kind == 'b' && pos > 0:
				op, err = r.Delete(pos - 1)
				cursors[k.Client] = collab.ID{}
				if pos > 1 {
					cursors[k.Client], _ = r.IDAt(pos - 2)
				}
			case k.Kind == 'b':
				return
			default:
				op, err = r.Insert(pos, rune('a'+k.R%26))
				cursors[k.Client] = op.ID
			}
			if err != nil {
				return
			}
			typed++
			row.CRDTOpsSent++
			data, _ := json.Marshal(op)
			upBytes += len(data)
			created, author := l.now, k.Client
			l.at(l.now+lat[author], func() { // at the relay
				seen := 0
				for j := range reps {
					if j == author {
						continue
					}
					j := j
					l.at(l.now+lat[j], func() {
						reps[j].Receive(op)
						seen++
						if seen == cfg.Clients-1 {
							visible = append(visible, l.now-created)
						}
					})
				}
			})
		})
	}
	l.run()
	row.CRDTConverged = true
	for _, r := range reps {
		if r.Text() != reps[0].Text() || r.Pending() != 0 {
			row.CRDTConverged = false
		}
		row.CRDTIntegrateStep += r.IntegrateSteps
	}
	r0 := reps[0]
	row.CRDTVisible = pct(visible)
	row.CRDTUpBytesPerKey = round2(float64(upBytes) / float64(max(typed, 1)))
	row.CRDTFinalChars = r0.Len()
	f := r0.Footprint()
	row.CRDTFootprint = f
	row.CRDTTombstonePct = round2(100 * float64(f.Tombstones) / float64(max(f.Visible+f.Tombstones, 1)))
	row.CRDTNaivePerChar = round2(float64(f.NaiveBytes) / float64(max(f.Visible, 1)))
	row.CRDTRunPerChar = round2(float64(f.RunBytes) / float64(max(f.Visible, 1)))
	row.CRDTMemoryBytes = (f.Visible + f.Tombstones) * collab.NodeBytes()
	// Quiescence: everyone reports its version vector; now every tombstone
	// is causally stable and safe GC drops them all.
	for _, r := range reps {
		for _, o := range reps {
			if o != r {
				r.ObserveVV(o.Site, o.VV())
			}
		}
		r.ObserveVV("seed", seed.VV())
	}
	r0.GC(collab.GCSafe)
	row.CRDTAfterGC = r0.Footprint()
	row.CRDTMemoryAfterGC = row.CRDTAfterGC.Visible * collab.NodeBytes()
	if r0.Text() != reps[len(reps)-1].Text() {
		row.CRDTConverged = false
	}
	return nil
}

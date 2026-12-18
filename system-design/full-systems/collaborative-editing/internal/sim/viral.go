// The viral document: 500 people editing one document while 10,000 more
// watch it, on a virtual clock.
//
// The simulation drives the real code (Cluster, Node.Submit with its
// transforms, op log and de-duplication, leases and failover, the presence
// throttle, the viewer relay) and models only what a laptop cannot show:
// network latency per client and the owner's CPU as a single FIFO queue,
// with a cost per operation, per transform and per message sent. The queue
// is bounded by estimated work (load shedding with 503 and a jittered
// retry), so overload shows up as errors and latency instead of an endless
// backlog.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"errors"
	"fmt"
	"math"
	"math/rand"
	"sort"
	"time"

	collab "tutorials/system-design/full-systems/collaborative-editing"
)

// ViralWorkload is the modelled traffic and cost.
type ViralWorkload struct {
	Editors       int     `json:"editors"`
	Viewers       int     `json:"viewers"`
	EditsPerS     float64 `json:"edits_per_s_per_editor"`
	CursorsPerS   float64 `json:"cursor_moves_per_s_per_editor"`
	DurationS     float64 `json:"duration_s"`
	InitialChars  int     `json:"initial_chars"`
	MinLatencyMs  float64 `json:"min_latency_ms"`
	MaxLatencyMs  float64 `json:"max_latency_ms"`
	ViewerLatency float64 `json:"viewer_latency_ms"`
	TickMs        float64 `json:"tick_ms"`
	LeaseTTLMs    float64 `json:"lease_ttl_ms"`
	Relays        int     `json:"relay_nodes"`
	RelayHopMs    float64 `json:"relay_hop_ms"`

	OpBaseUs       float64 `json:"cost_op_us"`
	TransformUs    float64 `json:"cost_transform_us"`
	EncodeUs       float64 `json:"cost_encode_item_us"`
	MsgUs          float64 `json:"cost_message_us"`
	ItemUs         float64 `json:"cost_item_per_recipient_us"`
	CursorUs       float64 `json:"cost_cursor_update_us"`
	LogMs          float64 `json:"log_write_ms"`
	LoadBaseMs     float64 `json:"load_base_ms"`
	LoadPerEntryUs float64 `json:"load_per_entry_us"`
	QueueLimitMs   float64 `json:"queue_limit_ms"`
	MaxTries       int     `json:"max_tries"`
	Seed           int64   `json:"seed"`
}

// DefaultViralWorkload is the README's viral document.
func DefaultViralWorkload() ViralWorkload {
	return ViralWorkload{Editors: 500, Viewers: 10000, EditsPerS: 1, CursorsPerS: 4, DurationS: 30, InitialChars: 2000,
		MinLatencyMs: 15, MaxLatencyMs: 150, ViewerLatency: 40, TickMs: 50, LeaseTTLMs: 2000, Relays: 4, RelayHopMs: 10,
		OpBaseUs: 50, TransformUs: 1, EncodeUs: 1, MsgUs: 2, ItemUs: 0.02, CursorUs: 2, LogMs: 3, LoadBaseMs: 50,
		LoadPerEntryUs: 2, QueueLimitMs: 500, MaxTries: 8, Seed: 42}
}

// ViralConfig is one row of the table.
type ViralConfig struct {
	Name         string  `json:"name"`
	Batch        bool    `json:"batched"`
	Relay        bool    `json:"viewer_relay"`
	CursorHz     float64 `json:"cursor_hz_cap"` // 0: every move broadcast at once
	CrashAtS     float64 `json:"crash_at_s"`
	AckBeforeLog bool    `json:"ack_before_log"`
}

// ViralComparison is the load-test table.
func ViralComparison() []ViralConfig {
	return []ViralConfig{
		{Name: "every op and cursor to everyone"},
		{Name: "batched 50 ms, viewers on owner", Batch: true, CursorHz: 5},
		{Name: "batched + viewer relay", Batch: true, Relay: true, CursorHz: 5},
		{Name: "relay + owner crash at 15 s", Batch: true, Relay: true, CursorHz: 5, CrashAtS: 15.03},
		{Name: "relay + crash, ack before log (bug)", Batch: true, Relay: true, CursorHz: 5, CrashAtS: 15.03, AckBeforeLog: true},
	}
}

// ViralResult is what one configuration measured.
type ViralResult struct {
	Config          ViralConfig `json:"config"`
	Keystrokes      int         `json:"keystrokes"`
	OpsSent         int         `json:"ops_sent"`
	OpsAcked        int         `json:"ops_acked"`
	Requests        int         `json:"requests"`
	Rejected        int         `json:"rejected_503"`
	Unavailable     int         `json:"owner_unavailable_503"`
	ErrorRatePct    float64     `json:"error_rate_pct"`
	FailedOps       int         `json:"ops_given_up"`
	AckedPerS       float64     `json:"acked_ops_per_s"`
	RTT             Percentiles `json:"op_round_trip"`
	ViewerLag       Percentiles `json:"viewer_lag"`
	OwnerCPUPct     float64     `json:"owner_cpu_pct"`
	FanoutPerS      float64     `json:"owner_messages_per_s"`
	CursorSent      int         `json:"cursor_broadcasts"`
	CursorMoves     int         `json:"cursor_moves"`
	TransformsPerOp float64     `json:"transforms_per_op"`
	FailoverMs      float64     `json:"failover_ms"`
	LostAckedOps    int         `json:"lost_acked_ops"`
	ClientsReload   int         `json:"clients_forced_to_reload"`
	DupResends      int         `json:"resends_deduplicated"`
	LogConsistent   bool        `json:"owner_text_equals_log"`
}

type vOp struct {
	seq, base, keys int
	op              collab.Op
	firstSent       float64
	tries           int
}

type vClient struct {
	id      string
	lat     float64
	seq     int
	out     *vOp
	keys    int
	ackRev  int
	dead    bool
	pending bool // a request is on the wire or queued
}

type vJob struct {
	kind  byte // 'o' op, 'c' cursor, 't' tick fan-out, 'l' load
	c     *vClient
	op    *vOp
	est   float64 // estimated cost, microseconds
	items int
	revs  []int
	pos   int
	rev   int
}

type vCPU struct {
	queue    []*vJob
	busy     bool
	gen      int
	queued   float64 // estimated microseconds waiting
	busyTime float64 // ms
	lastEnd  float64 // ms, when the last job finished
}

// RunViral runs one configuration.
func RunViral(w ViralWorkload, cfg ViralConfig) (ViralResult, error) {
	res := ViralResult{Config: cfg}
	clock := collab.NewManualClock(collab.Epoch)
	cursorInterval := time.Nanosecond
	if cfg.CursorHz > 0 {
		cursorInterval = time.Duration(float64(time.Second) / cfg.CursorHz)
	}
	cl := collab.NewCluster(collab.ClusterConfig{Nodes: 2, Clock: clock, LeaseTTL: time.Duration(w.LeaseTTLMs) * time.Millisecond,
		AckBeforeLog: cfg.AckBeforeLog, PresenceInterval: cursorInterval})
	rng := rand.New(rand.NewSource(w.Seed))
	initText := collab.RandomText(rng, w.InitialChars)
	const doc = "viral"
	if err := cl.Create(doc, "owner", initText); err != nil {
		return res, err
	}
	clients := make([]*vClient, w.Editors)
	for i := range clients {
		clients[i] = &vClient{id: fmt.Sprintf("e%03d", i), lat: math.Round(w.MinLatencyMs + rng.Float64()*(w.MaxLatencyMs-w.MinLatencyMs))}
		if err := cl.Store.SetRole(doc, clients[i].id, collab.RoleEditor); err != nil {
			return res, err
		}
	}
	recipients := w.Editors - 1
	if cfg.Relay {
		recipients += w.Relays
	} else {
		recipients += w.Viewers
	}
	l := &loop{}
	setClock := func() { clock.Set(collab.Epoch.Add(time.Duration(l.now * float64(time.Millisecond)))) }
	durMs := w.DurationS * 1000

	// Per revision: length, when editors get it, when viewers get it.
	lenAt := []int{w.InitialChars}
	sentAt := []float64{0}
	commitAt := []float64{0}
	var viewerLag []float64
	var rtts []float64
	acked := map[string]bool{}
	cpus := map[string]*vCPU{}
	cpuOf := func(node string) *vCPU {
		if cpus[node] == nil {
			cpus[node] = &vCPU{}
		}
		return cpus[node]
	}
	knownRev := func(c *vClient, t float64) int {
		// Highest revision whose broadcast reached c by time t.
		r := sort.Search(len(sentAt), func(i int) bool { return sentAt[i]+c.lat > t }) - 1
		return max(r, 0)
	}
	var pendingBroadcast []int
	lastOwner := ""
	crashAt := -1.0
	var start func(node string)
	var attempt func(c *vClient)
	var newOp func(c *vClient, keys int)

	fanoutCost := func(items int) float64 {
		return float64(items)*w.EncodeUs + float64(recipients)*(w.MsgUs+float64(items)*w.ItemUs)
	}
	opEstimate := func() float64 {
		e := w.OpBaseUs + 50*w.TransformUs
		if !cfg.Batch {
			e += fanoutCost(1)
		}
		return e
	}
	enqueue := func(node string, j *vJob) {
		cpu := cpuOf(node)
		cpu.queue = append(cpu.queue, j)
		cpu.queued += j.est
		if !cpu.busy {
			start(node)
		}
	}
	retryLater := func(c *vClient, delay float64) {
		c.out.tries++
		if c.out.tries >= w.MaxTries {
			res.FailedOps++
			c.out, c.pending = nil, false
			c.keys = 0
			return
		}
		l.at(l.now+delay+rng.Float64()*50, func() { attempt(c) })
	}
	ack := func(c *vClient, op *vOp, rev int) {
		if c.out != op {
			return
		}
		rtts = append(rtts, l.now-op.firstSent)
		res.OpsAcked++
		acked[fmt.Sprintf("%s/%d", c.id, op.seq)] = true
		c.ackRev = max(c.ackRev, rev)
		c.out, c.pending = nil, false
		if c.keys > 0 && !c.dead {
			k := c.keys
			c.keys = 0
			newOp(c, k)
		}
	}
	failover := func(node *collab.Node) {
		rev, _, _ := node.Read(doc)
		res.FailoverMs = math.Round(l.now - crashAt)
		if rev < len(lenAt)-1 {
			// Acknowledged revisions are gone: anyone who saw them must reload.
			for _, c := range clients {
				seen := max(knownRev(c, crashAt+c.lat), c.ackRev)
				if seen > rev && !c.dead {
					c.dead = true
					res.ClientsReload++
				}
			}
			lenAt, sentAt, commitAt = lenAt[:rev+1], sentAt[:rev+1], commitAt[:rev+1]
		}
		// Load snapshot + log tail before serving.
		entries := cl.Store.LastRev(doc)
		cost := w.LoadBaseMs*1000 + float64(entries)*w.LoadPerEntryUs
		enqueue(node.ID, &vJob{kind: 'l', est: cost})
	}

	start = func(node string) {
		cpu := cpuOf(node)
		if len(cpu.queue) == 0 {
			cpu.busy = false
			return
		}
		cpu.busy = true
		j := cpu.queue[0]
		cpu.queue = cpu.queue[1:]
		cpu.queued -= j.est
		gen := cpu.gen
		setClock()
		n := cl.Node(node)
		cost := j.est
		var done func()
		switch j.kind {
		case 'l':
		case 'o':
			before := n.Transforms()
			e, dup, err := n.Submit(doc, j.c.id, j.c.id, j.op.seq, j.op.base, j.op.op)
			after := n.Transforms()
			cost = w.OpBaseUs + float64(after-before)*w.TransformUs
			if !cfg.Batch && err == nil && !dup {
				cost += fanoutCost(1)
			}
			c, op := j.c, j.op
			switch {
			case errors.Is(err, collab.ErrFuture):
				if !c.dead {
					c.dead = true
					res.ClientsReload++
				}
				c.out, c.pending = nil, false
			case err != nil:
				l.at(l.now+c.lat, func() { retryLater(c, 100) })
			case dup:
				res.DupResends++
				l.at(l.now+cost/1000+c.lat, func() { ack(c, op, e.Rev) })
			default:
				done = func() {
					lenAt = append(lenAt, e.Len)
					commitAt = append(commitAt, l.now)
					ackSend := l.now
					if !cfg.AckBeforeLog {
						ackSend += w.LogMs
					}
					if cfg.Batch {
						pendingBroadcast = append(pendingBroadcast, e.Rev)
						sentAt = append(sentAt, math.Inf(1)) // set by the next fan-out
					} else {
						sentAt = append(sentAt, ackSend)
						viewerLag = append(viewerLag, ackSend+w.ViewerLatency-l.now)
						res.FanoutPerS += float64(recipients)
					}
					l.at(ackSend, func() {
						if cpuOf(node).gen != gen {
							return // crashed before the ack left
						}
						l.at(l.now+c.lat, func() { ack(c, op, e.Rev) })
					})
				}
			}
		case 'c':
			rev := min(j.rev, len(lenAt)-1)
			sent, _, err := n.UpdateCursor(doc, j.c.id, j.c.id, rev, j.pos%(lenAt[rev]+1))
			res.CursorMoves++
			if err == nil && sent {
				res.CursorSent++
				if !cfg.Batch {
					cost += fanoutCost(1)
					res.FanoutPerS += float64(recipients)
				}
			}
		case 't':
			cost = fanoutCost(j.items)
			revs := j.revs
			done = func() {
				res.FanoutPerS += float64(recipients)
				for _, r := range revs {
					if r < len(sentAt) {
						sentAt[r] = l.now
						if !cfg.Relay {
							viewerLag = append(viewerLag, l.now+w.ViewerLatency-commitAt[r])
						}
					}
				}
			}
		}
		l.at(l.now+cost/1000, func() {
			if cpuOf(node).gen != gen {
				return
			}
			cpu.busyTime += cost / 1000
			cpu.lastEnd = l.now
			if done != nil {
				done()
			}
			start(node)
		})
	}

	attempt = func(c *vClient) {
		res.Requests++
		op := c.out
		l.at(l.now+c.lat, func() {
			setClock()
			n, err := cl.Owner(doc)
			if err != nil {
				res.Unavailable++
				var un *collab.ErrUnavailable
				wait := 100.0
				if errors.As(err, &un) {
					wait = float64(un.RetryAfter.Milliseconds())
				}
				l.at(l.now+c.lat, func() { retryLater(c, wait) })
				return
			}
			if n.ID != lastOwner {
				if lastOwner != "" && crashAt >= 0 {
					failover(n)
				}
				lastOwner = n.ID
			}
			if c.dead || c.out != op {
				return
			}
			if cpuOf(n.ID).queued > w.QueueLimitMs*1000 {
				res.Rejected++
				l.at(l.now+c.lat, func() { retryLater(c, 100*math.Pow(2, float64(op.tries))) })
				return
			}
			enqueue(n.ID, &vJob{kind: 'o', c: c, op: op, est: opEstimate()})
		})
	}
	newOp = func(c *vClient, keys int) {
		base := knownRev(c, l.now)
		n := lenAt[base]
		var op collab.Op
		if keys == 1 && n > 0 && rng.Float64() < 0.2+0.4*float64(min(max(n-w.InitialChars, 0), w.InitialChars))/float64(w.InitialChars) {
			op = collab.DeleteAt(n, rng.Intn(n), 1)
		} else {
			op = collab.InsertAt(n, rng.Intn(n+1), collab.RandomText(rng, keys))
		}
		c.seq++
		c.out = &vOp{seq: c.seq, base: base, keys: keys, op: op, firstSent: l.now}
		c.pending = true
		res.OpsSent++
		attempt(c)
	}

	// Workload: Poisson keystrokes and cursor moves per editor.
	for _, c := range clients {
		c := c
		for t := rng.ExpFloat64() * 1000 / w.EditsPerS; t < durMs; t += rng.ExpFloat64() * 1000 / w.EditsPerS {
			l.at(t, func() {
				if c.dead {
					return
				}
				res.Keystrokes++
				if c.out != nil {
					c.keys++
					return
				}
				newOp(c, 1)
			})
		}
		for t := rng.ExpFloat64() * 1000 / w.CursorsPerS; t < durMs; t += rng.ExpFloat64() * 1000 / w.CursorsPerS {
			pos := rng.Intn(1 << 30)
			l.at(t, func() {
				if c.dead {
					return
				}
				rev := knownRev(c, l.now)
				l.at(l.now+c.lat, func() {
					setClock()
					node, err := cl.Owner(doc)
					if err != nil {
						return // cursor moves are dropped, never retried
					}
					cpu := cpuOf(node.ID)
					est := w.CursorUs
					if !cfg.Batch {
						est += fanoutCost(1)
					}
					if cpu.queued > w.QueueLimitMs*1000 {
						return
					}
					enqueue(node.ID, &vJob{kind: 'c', c: c, est: est, pos: pos, rev: rev})
				})
			})
		}
	}
	lastSent := 0
	for t := w.TickMs; t <= durMs+5000; t += w.TickMs {
		l.at(t, func() {
			setClock()
			before, _ := cl.Relay.Get(doc)
			cl.Tick() // flush (ack-before-log), lease renewal, relay publish, presence batch
			after, _ := cl.Relay.Get(doc)
			if cfg.Relay && after.Rev > before.Rev {
				for r := max(before.Rev+1, 1); r <= after.Rev && r < len(commitAt); r++ {
					viewerLag = append(viewerLag, l.now+w.RelayHopMs+w.ViewerLatency-commitAt[r])
				}
			}
			if !cfg.Batch || lastOwner == "" {
				return
			}
			node := cl.Node(lastOwner)
			if !node.Alive() {
				return
			}
			_, sent, _ := node.PresenceStats(doc)
			cursorItems := sent - lastSent
			lastSent = sent
			items := len(pendingBroadcast) + max(cursorItems, 0)
			if items == 0 {
				return
			}
			revs := pendingBroadcast
			pendingBroadcast = nil
			enqueue(lastOwner, &vJob{kind: 't', items: items, revs: revs, est: fanoutCost(items)})
		})
	}
	if cfg.CrashAtS > 0 {
		l.at(cfg.CrashAtS*1000, func() {
			setClock()
			crashAt = l.now
			lost, _ := cl.Crash(lastOwner)
			res.LostAckedOps = len(lost)
			cpu := cpuOf(lastOwner)
			cpu.gen++
			cpu.queue, cpu.queued, cpu.busy = nil, 0, false
			pendingBroadcast = nil
			lastSent = 0
			// Every client with a request on the dead owner gets a reset.
			for _, c := range clients {
				c := c
				if c.out != nil && !c.dead {
					op := c.out
					l.at(l.now+c.lat, func() {
						if c.out == op {
							retryLater(c, 0)
						}
					})
				}
			}
		})
	}
	l.run()

	// Verdict: is every acknowledged op in the log, and does the owner's
	// text equal a replay of the log?
	setClock()
	cl.Tick()
	logged := map[string]bool{}
	es, _ := cl.Store.ReadFrom(doc, 0)
	for _, e := range es {
		logged[fmt.Sprintf("%s/%d", e.Client, e.Seq)] = true
	}
	missing := 0
	for k := range acked {
		if !logged[k] {
			missing++
		}
	}
	if cfg.AckBeforeLog {
		res.LostAckedOps = max(res.LostAckedOps, missing)
	} else if missing > 0 {
		return res, fmt.Errorf("%d acknowledged ops missing from the log with log-before-ack", missing)
	}
	owner, err := cl.Owner(doc)
	if err == nil {
		rev, text, _ := owner.Read(doc)
		replay, _ := cl.Store.TextAt(doc, rev)
		res.LogConsistent = replay == text
	}
	// CPU over the run (or longer, if an overloaded queue kept working).
	busy, span := 0.0, durMs
	for _, cpu := range cpus {
		busy += cpu.busyTime
		span = max(span, cpu.lastEnd)
	}
	res.OwnerCPUPct = round2(100 * busy / span)
	res.FanoutPerS = math.Round(res.FanoutPerS / w.DurationS)
	res.AckedPerS = round2(float64(res.OpsAcked) / w.DurationS)
	res.ErrorRatePct = round2(100 * float64(res.Rejected+res.Unavailable) / float64(max(res.Requests, 1)))
	res.RTT = pct(rtts)
	res.ViewerLag = pct(viewerLag)
	res.TransformsPerOp = round2(float64(totalTransforms(cl)) / float64(max(len(es), 1)))
	return res, nil
}

func totalTransforms(cl *collab.Cluster) int {
	t := 0
	for _, n := range cl.Nodes() {
		t += n.Transforms()
	}
	return t
}

// RunViralAll runs every configuration of the table.
func RunViralAll(w ViralWorkload, cfgs []ViralConfig) ([]ViralResult, error) {
	var out []ViralResult
	for _, c := range cfgs {
		r, err := RunViral(w, c)
		if err != nil {
			return nil, fmt.Errorf("%s: %w", c.Name, err)
		}
		out = append(out, r)
	}
	return out, nil
}

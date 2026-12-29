// Package scenarios holds the deterministic scripts behind the worked
// examples and the regression golden files. cmd/golden writes their output
// to tests/regression/golden, cmd/demo prints it, and the regression tests
// run them again and compare, so the three can never drift apart.
//
// Every scenario runs the real code of the lesson (Queue, SpillQueue,
// Credits, SendWindow and RecvWindow, AIMD, TokenBucket, Vegas and
// gradient limits, Batcher, PartitionBuffers and the assignors) on a
// virtual clock or in fixed steps.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"container/heap"
	"fmt"
	"math"
	"math/rand/v2"
	"sort"
	"time"

	bp "tutorials/system-design/messaging/back-pressure"
	"tutorials/system-design/messaging/back-pressure/internal/sim"
)

// Golden maps a golden-file name (without .json) to the value stored in it.
type Golden map[string]any

// Examples are the worked examples, in README order.
var Examples = []string{"no_back_pressure", "blocking_and_drops", "credit_flow_control", "rate_control",
	"sink_concurrency_and_batching", "broker_and_partitions"}

// All runs every scenario, the simulations included.
func All() Golden {
	g := Golden{
		"no_back_pressure":              NoBackPressure(),
		"blocking_and_drops":            BlockingAndDrops(),
		"credit_flow_control":           CreditFlowControl(),
		"rate_control":                  RateControl(),
		"sink_concurrency_and_batching": SinkConcurrencyAndBatching(),
		"broker_and_partitions":         BrokerAndPartitions(),
	}
	for k, v := range Simulations() {
		g[k] = v
	}
	return g
}

// Simulations runs the three load-test simulations.
func Simulations() Golden {
	strategies := sim.RunAll(sim.StrategyComparison())
	return Golden{
		"load_test_simulation": map[string]any{"workload": sim.Workload(), "results": strategies,
			"consistency": sim.ConsistencyTable(strategies)},
		"concurrency_simulation": concurrency(),
		"fairness_simulation": map[string]any{
			"workload": "tenant a: 200 msg/s, 2,600 msg/s from 10 s to 20 s; tenants b, c, d: 100 msg/s each; same sink (1,000 msg/s)",
			"results":  sim.RunAll(sim.FairnessComparison())},
	}
}

func r3(x float64) float64 { return math.Round(x*1000) / 1000 }

// LimitPoint is one second of a writer-limit timeline.
type LimitPoint struct {
	AtS           float64 `json:"t_s"`
	Limit         int     `json:"limit"`
	Inflight      int     `json:"inflight"`
	SinkWaiting   int     `json:"queued_inside_sink"`
	DeliveredPerS float64 `json:"delivered_per_s"`
	Source        int     `json:"waiting_at_source"`
}

func concurrency() map[string]any {
	rs := sim.RunAll(sim.ConcurrencyComparison())
	timelines := map[string][]LimitPoint{}
	for i := range rs {
		var pts []LimitPoint
		for _, p := range rs[i].Timeline {
			if p.T > 60 {
				break
			}
			pts = append(pts, LimitPoint{AtS: p.T, Limit: p.Limit, Inflight: p.SinkInflight, SinkWaiting: p.SinkWaiting,
				DeliveredPerS: p.DeliveredPerS, Source: p.Source})
		}
		timelines[rs[i].Name] = pts
		rs[i].Timeline, rs[i].LatencyByArrival = nil, nil
	}
	return map[string]any{
		"workload":  "same overload, block entry; the sink drops from 20 to 10 slots from 25 s to 35 s (a compaction)",
		"results":   rs,
		"timelines": timelines,
	}
}

// ---------------------------------------------------------------------------
// 1. What goes wrong without back-pressure.

// LittleRow compares the wait Little's law predicts from the queue depth
// at that moment with the wait measured for the messages of the next second.
type LittleRow struct {
	AtS             float64 `json:"at_s"`
	QueueDepth      int     `json:"queue_depth"`
	ThroughputPerS  float64 `json:"throughput_per_s"`
	PredictedWaitMs float64 `json:"predicted_wait_ms"`
	MeasuredWaitMs  float64 `json:"measured_wait_ms"`
	MemoryMB        float64 `json:"memory_mb"`
}

// TimePoint is a short timeline row.
type TimePoint struct {
	AtS           float64 `json:"t_s"`
	QueueDepth    int     `json:"queue_depth"`
	MemoryMB      float64 `json:"memory_mb"`
	DeliveredPerS float64 `json:"delivered_per_s"`
	Down          bool    `json:"down,omitempty"`
}

func depth(p sim.Point) int { return p.EntryDepth + p.EnrichDepth + p.SinkQueueDepth + p.SinkInflight }

// NoBackPressure: 1,500 msg/s into a sink that does 1,000, unbounded
// queues, 16 MiB of memory; then the same with clients that resend after a
// 2 s timeout.
func NoBackPressure() map[string]any {
	base := func(name string, s sim.Strategy) sim.Config {
		c := sim.Overload(name, s)
		c.BaseRate, c.BurstRate = 1500, 1500
		c.ArrivalsEnd, c.Horizon = 60*time.Second, 60*time.Second
		c.Timeline = time.Second
		return c
	}
	plain := sim.Run(base("unbounded", sim.Unbounded))
	retry := sim.Run(base("unbounded + client retries", sim.UnboundedRetries))

	var little []LittleRow
	for _, p := range plain.Timeline {
		t := int(math.Round(p.T))
		if t%5 != 0 || t > 30 || p.Down {
			continue
		}
		d := depth(p)
		x := p.DeliveredPerS
		row := LittleRow{AtS: p.T, QueueDepth: d, ThroughputPerS: x, MemoryMB: p.MemoryMB, MeasuredWaitMs: -1}
		if x > 0 {
			row.PredictedWaitMs = r3(float64(d) / x * 1000)
		}
		// The average over the messages that arrive in the second after t.
		if t < len(plain.LatencyByArrival) {
			row.MeasuredWaitMs = plain.LatencyByArrival[t]
		}
		little = append(little, row)
	}
	timeline := func(r sim.Result) []TimePoint {
		var out []TimePoint
		for _, p := range r.Timeline {
			if int(math.Round(p.T))%2 != 0 {
				continue
			}
			out = append(out, TimePoint{AtS: p.T, QueueDepth: depth(p), MemoryMB: p.MemoryMB, DeliveredPerS: p.DeliveredPerS, Down: p.Down})
		}
		return out
	}
	summary := func(r sim.Result) map[string]any {
		return map[string]any{"offered": r.Offered, "delivered": r.Delivered, "lost": r.Lost, "duplicates_written": r.Duplicates,
			"crashes": r.Crashes, "first_crash_at_s": r.FirstCrashAtS, "sends": r.Sends,
			"sends_per_message": r3(float64(r.Sends) / float64(r.Offered)), "goodput_10_30_s_per_s": r.GoodputPerS,
			"p50_ms": r.P50Ms, "p99_ms": r.P99Ms, "drop_events": r.DropEvents}
	}
	growth := 1500.0 - 1000.0
	return map[string]any{
		"workload":              "1,500 msg/s for 60 s into a sink that writes 1,000 msg/s; every queue unbounded; 1 KiB per message; the process dies past 16 MiB of buffers and restarts empty after 5 s",
		"expected_growth_per_s": growth,
		"expected_oom_after_s":  r3(float64(16<<20) / bp.MessageBytes / growth),
		"littles_law":           little,
		"unbounded":             summary(plain),
		"unbounded_timeline":    timeline(plain),
		"with_client_retries":   summary(retry),
		"with_retries_timeline": timeline(retry),
	}
}

// ---------------------------------------------------------------------------
// 2. Blocking propagates upstream; drop policies choose who is lost.

// PropagationStep is one tick of the blocking trace.
type PropagationStep struct {
	Tick       int    `json:"tick"`
	Entry      int    `json:"entry"`
	Enrich     int    `json:"enrich"`
	Sink       int    `json:"sink"`
	Producer   string `json:"producer"`
	Blocked    string `json:"blocked,omitempty"`
	WrittenSum int    `json:"written"`
}

// SurvivorRow is what one policy kept of a burst of 12.
type SurvivorRow struct {
	Policy   string   `json:"policy"`
	Kept     []uint64 `json:"kept_in_order"`
	Lost     []uint64 `json:"lost"`
	Waiting  []uint64 `json:"still_at_producer,omitempty"`
	OnDisk   int      `json:"peak_on_disk,omitempty"`
	Comments string   `json:"comment"`
}

// BlockingAndDrops: three Block queues of 4; the producer sends one
// message per tick, ingest and enrich move one per tick, the sink writes
// one every third tick. Then a burst of 12 into one queue of 4 under every
// policy.
func BlockingAndDrops() map[string]any {
	q := func(name string) *bp.Queue[uint64] {
		return bp.NewQueue[uint64](bp.QueueConfig{Name: name, Capacity: 4, Policy: bp.Block})
	}
	entry, enrich, sink := q("entry"), q("enrich"), q("sink")
	var steps []PropagationStep
	next, written := uint64(1), 0
	var pending *uint64
	for tick := 1; tick <= 20; tick++ {
		blocked := []string{}
		// The sink writes one message every third tick.
		if tick%3 == 0 {
			if _, ok := sink.Poll(); ok {
				written++
			}
		}
		// enrich -> sink, then ingest -> enrich: one message each per tick.
		if enrich.Len() > 0 {
			if sink.Full() {
				blocked = append(blocked, "enrich")
			} else {
				m, _ := enrich.Poll()
				sink.Offer(m)
			}
		}
		if entry.Len() > 0 {
			if enrich.Full() {
				blocked = append(blocked, "ingest")
			} else {
				m, _ := entry.Poll()
				enrich.Offer(m)
			}
		}
		// The producer sends one new message per tick.
		producer := ""
		if pending == nil {
			v := next
			next++
			pending = &v
		}
		if res, _ := entry.Offer(*pending); res == bp.Full {
			producer = fmt.Sprintf("waits with message %d (entry full)", *pending)
			blocked = append(blocked, "producer")
		} else {
			producer = fmt.Sprintf("sent message %d", *pending)
			pending = nil
		}
		step := PropagationStep{Tick: tick, Entry: entry.Len(), Enrich: enrich.Len(), Sink: sink.Len(), Producer: producer, WrittenSum: written}
		if len(blocked) > 0 {
			sort.Strings(blocked)
			step.Blocked = fmt.Sprint(blocked)
		}
		steps = append(steps, step)
	}

	burst := func(p bp.Policy) SurvivorRow {
		qq := bp.NewQueue[uint64](bp.QueueConfig{Name: "q", Capacity: 4, Policy: p, SampleEvery: 2})
		row := SurvivorRow{Policy: p.String()}
		for id := uint64(1); id <= 12; id++ {
			switch res, ev := qq.Offer(id); res {
			case bp.Full:
				row.Waiting = append(row.Waiting, id)
			case bp.DroppedNewest, bp.Sampled:
				row.Lost = append(row.Lost, id)
			case bp.AcceptedDroppedOldest:
				row.Lost = append(row.Lost, ev)
			}
		}
		row.Kept = qq.Items()
		return row
	}
	rows := []SurvivorRow{burst(bp.Block), burst(bp.DropNewest), burst(bp.DropOldest), burst(bp.Sample)}
	rows[0].Comments = "nothing lost: 8 messages wait at the producer, which is slowed to the consumer's pace"
	rows[1].Comments = "keeps the oldest; the newest data is lost (good when old work is already promised)"
	rows[2].Comments = "keeps the freshest; the oldest is lost (good for telemetry and prices, where only the latest matters)"
	rows[3].Comments = "below half full everything is kept; past it, 1 in 2; full: drop newest (a thinned but spread sample)"
	sp := bp.NewSpillQueue(2, 4, bp.NewMemStore())
	srow := SurvivorRow{Policy: "spill (2 in memory, 4 on disk)"}
	for id := uint64(1); id <= 12; id++ {
		if res, _ := sp.Offer(bp.Message{ID: id}); res == bp.DroppedNewest {
			srow.Lost = append(srow.Lost, id)
		}
	}
	srow.OnDisk = sp.Stats().PeakDisk
	for {
		m, ok := sp.Poll()
		if !ok {
			break
		}
		srow.Kept = append(srow.Kept, m.ID)
	}
	srow.Comments = "memory holds 2, disk 4 more, in one FIFO order; past both caps it drops the newest"
	rows = append(rows, srow)
	return map[string]any{
		"propagation_setup": "entry, enrich and sink queues of 4 (block); producer 1 msg/tick; ingest and enrich move 1 msg/tick; sink writes 1 every 3rd tick",
		"propagation":       steps,
		"burst_setup":       "12 messages offered at once to one queue of 4, nothing taken out meanwhile",
		"burst":             rows,
	}
}

// ---------------------------------------------------------------------------
// 3. Credit-based flow control.

// DemandStep is one tick of the request(n) trace.
type DemandStep struct {
	Tick      int    `json:"tick"`
	Event     string `json:"event"`
	Credits   int    `json:"credits"`
	Buffered  int    `json:"subscriber_buffer"`
	Processed int    `json:"processed"`
}

// WindowRow is one window size in the bandwidth-delay table.
type WindowRow struct {
	WindowKiB       int     `json:"window_kib"`
	BoundPerS       float64 `json:"bound_per_s"` // the smaller of window / RTT and the receiver's 1,000/s
	MeasuredPerS    float64 `json:"measured_per_s"`
	PeakReceiverBuf int     `json:"peak_receiver_buffer"`
	WindowUpdates   int     `json:"window_updates"`
}

// CreditFlowControl: a request(n) trace, then HTTP/2-style windows over a
// 40 ms round trip.
func CreditFlowControl() map[string]any {
	// A subscriber with a buffer of 4 asks for 4, then asks for 2 more each
	// time it has processed 2 (replenishing half its buffer, as Reactor's
	// limitRate does at 75%). The publisher has 10 items and sends one per
	// tick while it has credit; the subscriber processes one item every
	// second tick.
	c := bp.NewCredits(4)
	var steps []DemandStep
	steps = append(steps, DemandStep{Tick: 0, Event: "subscribe: request(4)", Credits: c.Available()})
	buf, processed, sent, sinceRequest := 0, 0, 0, 0
	for tick := 1; processed < 10 && tick <= 40; tick++ {
		ev := ""
		if sent < 10 {
			if c.TryAcquire() {
				sent++
				buf++
				ev = fmt.Sprintf("onNext(item %d)", sent)
			} else {
				ev = "publisher has items but no credit: waits"
			}
		}
		if tick%2 == 0 && buf > 0 {
			buf--
			processed++
			sinceRequest++
			if ev != "" {
				ev += "; "
			}
			ev += fmt.Sprintf("subscriber processes item %d", processed)
			if sinceRequest == 2 && processed < 10 {
				sinceRequest = 0
				c.Request(2)
				ev += "; request(2)"
			}
		}
		if ev == "" {
			continue
		}
		steps = append(steps, DemandStep{Tick: tick, Event: ev, Credits: c.Available(), Buffered: buf, Processed: processed})
	}
	st := c.Stats()

	// Bandwidth-delay: 1 KiB messages, 40 ms round trip, a receiver that
	// processes 1,000 msg/s and sends WINDOW_UPDATE at half the window.
	var rows []WindowRow
	for _, kib := range []int{16, 32, 64, 128, 256} {
		rows = append(rows, windowRun(kib, 40*time.Millisecond, time.Millisecond, 10*time.Second))
	}
	return map[string]any{
		"demand_setup":       "subscriber buffer 4, request(4) then request(2) after every 2 processed; publisher has 10 items, sends 1 per tick with credit; subscriber processes 1 every 2nd tick",
		"demand":             steps,
		"demand_totals":      st,
		"window_setup":       "1 KiB messages, 40 ms round trip, receiver processes 1,000 msg/s, WINDOW_UPDATE once half the window is consumed, 10 s",
		"window":             rows,
		"bdp_for_1000_per_s": bp.WindowFor(1000*1024, 0.040) / 1024,
	}
}

type ev struct {
	at  time.Duration
	seq int
	fn  func()
}
type evq []*ev

func (h evq) Len() int { return len(h) }
func (h evq) Less(i, j int) bool {
	if h[i].at != h[j].at {
		return h[i].at < h[j].at
	}
	return h[i].seq < h[j].seq
}
func (h evq) Swap(i, j int) { h[i], h[j] = h[j], h[i] }
func (h *evq) Push(x any)   { *h = append(*h, x.(*ev)) }
func (h *evq) Pop() any {
	o := *h
	e := o[len(o)-1]
	*h = o[:len(o)-1]
	return e
}

// loop is a tiny discrete-event loop for the examples.
type loop struct {
	h   evq
	seq int
	now time.Duration
}

func (l *loop) after(d time.Duration, fn func()) {
	l.seq++
	heap.Push(&l.h, &ev{at: l.now + d, seq: l.seq, fn: fn})
}

func (l *loop) run(until time.Duration) {
	for len(l.h) > 0 {
		e := heap.Pop(&l.h).(*ev)
		if e.at > until {
			return
		}
		l.now = e.at
		e.fn()
	}
}

func windowRun(kib int, rtt, service, dur time.Duration) WindowRow {
	const msg = 1024
	size := int64(kib) * 1024
	l := &loop{}
	send, recv := bp.NewSendWindow(size), bp.NewRecvWindow(size)
	buf, peak, done, busy := 0, 0, 0, false
	var process func()
	process = func() {
		if busy || buf == 0 {
			return
		}
		busy = true
		l.after(service, func() {
			busy = false
			buf--
			done++
			if inc := recv.Consumed(msg); inc > 0 {
				l.after(rtt/2, func() {
					send.Apply(inc)
					pumpSend(l, send, rtt, &buf, &peak, process)
				})
			}
			process()
		})
	}
	pumpSend(l, send, rtt, &buf, &peak, process)
	l.run(dur)
	return WindowRow{WindowKiB: kib, BoundPerS: r3(math.Min(1000, bp.MaxThroughput(float64(kib), rtt.Seconds()))),
		MeasuredPerS: r3(float64(done) / dur.Seconds()), PeakReceiverBuf: peak, WindowUpdates: recv.Updates()}
}

// pumpSend sends while the window allows; each message arrives half a
// round trip later.
func pumpSend(l *loop, w *bp.SendWindow, rtt time.Duration, buf, peak *int, process func()) {
	for w.TrySend(1024) {
		l.after(rtt/2, func() {
			*buf++
			if *buf > *peak {
				*peak = *buf
			}
			process()
		})
	}
}

// ---------------------------------------------------------------------------
// 4. Rate control: AIMD and the edge limit.

// RatePoint is one sample of the AIMD trace.
type RatePoint struct {
	AtS       float64 `json:"t_s"`
	Rate      float64 `json:"rate"`
	Capacity  float64 `json:"capacity"`
	Queue     float64 `json:"queue"`
	Congested bool    `json:"congested,omitempty"`
}

// PhaseRow summarises one capacity phase of the AIMD trace.
type PhaseRow struct {
	FromS          float64 `json:"from_s"`
	ToS            float64 `json:"to_s"`
	Capacity       float64 `json:"capacity"`
	AvgRate        float64 `json:"avg_rate"`
	UtilisationPct float64 `json:"utilisation_pct"`
	MaxQueue       float64 `json:"max_queue"`
	Decreases      int     `json:"decreases"`
}

// EdgeRow is one client behaviour against the edge limit.
type EdgeRow struct {
	Clients        string  `json:"clients"`
	Rejected429    int     `json:"rejected_429"`
	RequestsPerMsg float64 `json:"requests_per_message"`
	Delivered      int     `json:"delivered"`
	Lost           int     `json:"lost"`
	Reordered      int     `json:"reordered"`
	P99Ms          float64 `json:"p99_ms"`
}

// RateControl: one AIMD producer against a sink whose capacity halves for
// 10 s; then the load-test overload through a 1,000/s edge limit with
// three kinds of clients.
func RateControl() map[string]any {
	a := bp.NewAIMD(200, 50, 3000, 50, 0.5)
	capAt := func(t float64) float64 {
		if t >= 10 && t < 20 {
			return 500
		}
		return 1000
	}
	const dt, mark = 0.1, 200.0
	queue := 0.0
	var trace []RatePoint
	phases := []PhaseRow{{FromS: 0, ToS: 10, Capacity: 1000}, {FromS: 10, ToS: 20, Capacity: 500}, {FromS: 20, ToS: 30, Capacity: 1000}}
	sums := make([]float64, len(phases))
	for i := 0; i < 300; i++ {
		t := float64(i) * dt
		c := capAt(t)
		rate := a.Rate
		queue = math.Max(0, queue+(rate-c)*dt)
		congested := queue > mark
		ph := int(t / 10)
		sums[ph] += rate
		phases[ph].MaxQueue = math.Max(phases[ph].MaxQueue, r3(queue))
		if congested {
			phases[ph].Decreases++
		}
		if i%5 == 0 {
			trace = append(trace, RatePoint{AtS: r3(t), Rate: r3(rate), Capacity: c, Queue: r3(queue), Congested: congested})
		}
		a.Update(congested)
	}
	for i := range phases {
		phases[i].AvgRate = r3(sums[i] / 100)
		phases[i].UtilisationPct = r3(100 * math.Min(phases[i].AvgRate, phases[i].Capacity) / phases[i].Capacity)
	}

	edge := func(name string, mut func(*sim.Config)) EdgeRow {
		c := sim.Overload(name, sim.EdgeLimit)
		mut(&c)
		r := sim.Run(c)
		return EdgeRow{Clients: name, Rejected429: r.Rejected429, RequestsPerMsg: r3(float64(r.Rejected429+r.Sends) / float64(r.Offered)),
			Delivered: r.Delivered, Lost: r.Lost, Reordered: r.Reordered, P99Ms: r.P99Ms}
	}
	rows := []EdgeRow{
		edge("wait Retry-After + up to 1 s jitter, 6 tries", func(*sim.Config) {}),
		edge("wait Retry-After, no jitter, 6 tries", func(c *sim.Config) { c.EdgeJitter = 0 }),
		edge("wait Retry-After + jitter, 20 tries", func(c *sim.Config) { c.EdgeMaxAttempts = 20 }),
		edge("ignore Retry-After: retry every 50 ms, 40 tries", func(c *sim.Config) { c.EdgeIgnoreRetry, c.EdgeMaxAttempts = true, 40 }),
	}
	return map[string]any{
		"aimd_setup":  "one producer, AIMD: +50 msg/s every 100 ms, x0.5 when the queue is over 200 (the congestion mark); sink 1,000 msg/s, 500 from 10 s to 20 s",
		"aimd_trace":  trace,
		"aimd_phases": phases,
		"edge_setup":  "the load-test overload (3,000 msg/s for 5 s) through a token bucket of 1,000/s, burst 500; refused requests get 429 and Retry-After in whole seconds",
		"edge":        rows,
	}
}

// ---------------------------------------------------------------------------
// 5. The writer: concurrency limits and batching.

// LimitStep is one update of an adaptive limit.
type LimitStep struct {
	RTTMs         float64 `json:"rtt_ms"`
	QueueEstimate float64 `json:"queue_estimate,omitempty"`
	ShortMs       float64 `json:"short_rtt_ms,omitempty"`
	LongMs        float64 `json:"long_rtt_ms,omitempty"`
	Limit         int     `json:"limit_after"`
	Why           string  `json:"why"`
}

// BatchRow is one batch setting.
type BatchRow struct {
	BatchSize      int     `json:"batch_size"`
	LingerMs       float64 `json:"linger_ms"`
	CapacityPerS   float64 `json:"writer_capacity_per_s"`
	ThroughputPerS float64 `json:"throughput_per_s"`
	WritesPerS     float64 `json:"writes_per_s"`
	AvgBatch       float64 `json:"avg_batch"`
	P50Ms          float64 `json:"p50_ms"`
	P99Ms          float64 `json:"p99_ms"`
	Backlog        int     `json:"backlog_at_end"`
}

// SinkConcurrencyAndBatching: Vegas and gradient updates step by step on
// the RTTs a sink with 20 slots produces, then batch size against latency.
func SinkConcurrencyAndBatching() map[string]any {
	v := bp.NewVegasLimit(20, 200)
	var vegas []LimitStep
	for _, rttMs := range []float64{20, 20, 21, 24, 30, 36, 30, 24, 22} {
		rtt := time.Duration(rttMs * float64(time.Millisecond))
		before := v.Current()
		v.Update(bp.RTTSample{RTT: rtt, Inflight: before})
		q := v.QueueEstimate(rtt)
		why := "queue estimate between alpha and beta: hold"
		switch {
		case v.Current() > before+1:
			why = "queue estimate <= 1: grow by beta (6)"
		case v.Current() > before:
			why = "queue estimate < alpha (3): grow by 1"
		case v.Current() < before:
			why = "queue estimate > beta (6): shrink by 1"
		}
		vegas = append(vegas, LimitStep{RTTMs: rttMs, QueueEstimate: q, Limit: v.Current(), Why: why})
	}
	g := bp.NewGradientLimit(60, 200)
	// 600 writes at 20 ms with the writer nearly idle teach the long
	// average that 20 ms is normal without moving the limit.
	for i := 0; i < 600; i++ {
		g.Update(bp.RTTSample{RTT: 20 * time.Millisecond, Inflight: 0})
	}
	var grad []LimitStep
	for _, rttMs := range []float64{20, 20, 60, 60, 60, 60, 60, 60, 60, 60, 20, 20, 20, 20} {
		before := g.Current()
		g.Update(bp.RTTSample{RTT: time.Duration(rttMs * float64(time.Millisecond)), Inflight: before})
		s, l := g.RTTs()
		gr := math.Max(0.5, math.Min(1, 1.5*l/s))
		why := fmt.Sprintf("short/long %.2f, gradient %.2f, target %d x %.2f + 4 = %.1f", s/l, gr, before, gr, float64(before)*gr+4)
		grad = append(grad, LimitStep{RTTMs: rttMs, ShortMs: r3(s * 1000), LongMs: r3(l * 1000), Limit: g.Current(), Why: why})
	}

	var batches []BatchRow
	for _, b := range []struct {
		n      int
		linger time.Duration
	}{{1, 0}, {10, 20 * time.Millisecond}, {50, 20 * time.Millisecond}, {200, 20 * time.Millisecond}, {200, 100 * time.Millisecond}} {
		batches = append(batches, batchRun(b.n, b.linger))
	}
	return map[string]any{
		"vegas_setup":    "VegasLimit starting at 20, min RTT 20 ms; queue estimate = limit x (1 - minRTT / RTT); alpha 3, beta 6 (x log10 step 1)",
		"vegas_steps":    vegas,
		"gradient_setup": "GradientLimit at 60 after 600 writes of 20 ms (long average 20 ms); tolerance 1.5, queue allowance 4, smoothing 0.2; short average of 10 samples, long of 600",
		"gradient_steps": grad,
		"batch_setup":    "Poisson 800 msg/s for 20 s into one writer; a write of n messages costs 5 ms + 0.2 ms x n",
		"batches":        batches,
	}
}

func batchRun(size int, linger time.Duration) BatchRow {
	const rate = 800.0
	dur := 20 * time.Second
	overhead, per := 5*time.Millisecond, 200*time.Microsecond
	rng := rand.New(rand.NewPCG(11, 12))
	l := &loop{}
	b := bp.NewBatcher[time.Duration](size, linger)
	var ready [][]time.Duration
	busy := false
	var lat []float64
	writes, done := 0, 0
	var write func()
	write = func() {
		if busy || len(ready) == 0 {
			return
		}
		batch := ready[0]
		ready = ready[1:]
		busy = true
		writes++
		l.after(bp.WriteCost(len(batch), overhead, per), func() {
			busy = false
			for _, created := range batch {
				lat = append(lat, float64(l.now-created)/float64(time.Millisecond))
			}
			done += len(batch)
			write()
		})
	}
	var arrive func()
	arrive = func() {
		next := time.Duration(rng.ExpFloat64() / rate * float64(time.Second))
		if l.now+next >= dur {
			return
		}
		l.after(next, func() {
			at := bp.Epoch.Add(l.now)
			if full := b.Add(at, l.now); full != nil {
				ready = append(ready, full)
				write()
			} else if b.Len() == 1 && linger > 0 {
				l.after(b.Deadline().Sub(at), func() {
					if due := b.Due(bp.Epoch.Add(l.now)); due != nil {
						ready = append(ready, due)
						write()
					}
				})
			}
			arrive()
		})
	}
	arrive()
	l.run(dur)
	backlog := b.Len()
	for _, r := range ready {
		backlog += len(r)
	}
	row := BatchRow{BatchSize: size, LingerMs: float64(linger.Milliseconds()), CapacityPerS: r3(bp.BatchCapacity(size, overhead, per)),
		ThroughputPerS: r3(float64(done) / dur.Seconds()), WritesPerS: r3(float64(writes) / dur.Seconds()),
		P50Ms: r3(bp.Percentile(lat, 50)), P99Ms: r3(bp.Percentile(lat, 99)), Backlog: backlog}
	if writes > 0 {
		row.AvgBatch = r3(float64(done) / float64(writes))
	}
	return row
}

// ---------------------------------------------------------------------------
// 6. Across a broker: lag, pausing partitions, a hot partition, rebalancing.

// BrokerRow is one broker configuration.
type BrokerRow struct {
	Name             string  `json:"name"`
	LagAt10s         []int64 `json:"lag_per_partition_at_10s"`
	LagAt20s         []int64 `json:"lag_per_partition_at_20s"`
	HotLagGrowthPerS float64 `json:"hot_partition_lag_growth_per_s"`
	MaxColdLag       int64   `json:"max_lag_other_partitions"`
	Pauses           int     `json:"pauses"`
	Moved            int     `json:"partitions_moved_at_rebalance,omitempty"`
	StoppedMs        int     `json:"consumption_stopped_ms_at_rebalance,omitempty"`
	PeakBuffered     int     `json:"peak_buffered_messages"`
}

type brokerOpts struct {
	name        string
	shared      bool
	addAt       time.Duration // 0: no new consumer
	cooperative bool          // sticky and only moved partitions stop
	hotShare    float64
}

// BrokerAndPartitions: 8 partitions, 4,000 msg/s, partition 3 gets 40%.
// Each consumer handles 2,500 msg/s, at most 1,000 msg/s per partition
// (one thread per partition keeps per-key order). Buffers pause a
// partition at 500 messages and resume it at 250.
func BrokerAndPartitions() map[string]any {
	rows := []BrokerRow{
		brokerRun(brokerOpts{name: "per-partition buffers, 2 consumers", hotShare: 0.4}),
		brokerRun(brokerOpts{name: "one shared buffer, 2 consumers", shared: true, hotShare: 0.4}),
		brokerRun(brokerOpts{name: "per-partition, 3rd consumer at 10 s, eager range rebalance", hotShare: 0.4, addAt: 10 * time.Second}),
		brokerRun(brokerOpts{name: "per-partition, 3rd consumer at 10 s, cooperative sticky", hotShare: 0.4, addAt: 10 * time.Second, cooperative: true}),
		brokerRun(brokerOpts{name: "per-partition, no hot partition (even keys)", hotShare: 0.125}),
	}
	two := []string{"c1", "c2"}
	three := []string{"c1", "c2", "c3"}
	r2 := bp.AssignRange(8, two)
	return map[string]any{
		"setup":               "8 partitions, 4,000 msg/s; partition 3 gets 40% (1,600 msg/s); consumers do 2,500 msg/s each, 1,000 msg/s per partition at most; buffers pause a partition at 500 and resume at 250; 20 s",
		"rows":                rows,
		"assignment_2":        r2,
		"range_assignment_3":  bp.AssignRange(8, three),
		"sticky_assignment_3": bp.AssignSticky(r2, 8, three),
		"range_moved":         bp.Moved(r2, bp.AssignRange(8, three)),
		"sticky_moved":        bp.Moved(r2, bp.AssignSticky(r2, 8, three)),
	}
}

func brokerRun(o brokerOpts) BrokerRow {
	const parts = 8
	const tick = 10 * time.Millisecond
	const total = 4000.0
	rates := make([]float64, parts)
	for p := range rates {
		rates[p] = total * (1 - o.hotShare) / (parts - 1)
	}
	rates[3] = total * o.hotShare
	logEnd := make([]float64, parts)  // produced (fractional, fluid producer)
	fetched := make([]int64, parts)   // next offset to fetch
	committed := make([]int64, parts) // processed
	consumers := []string{"c1", "c2"}
	assign := bp.AssignRange(parts, consumers)
	bufs := map[string]*bp.PartitionBuffers[int64]{}
	for _, c := range []string{"c1", "c2", "c3"} {
		bufs[c] = bp.NewPartitionBuffers[int64](500, 250, o.shared)
	}
	stoppedUntil := make([]time.Duration, parts)
	row := BrokerRow{Name: o.name}
	perConsumer := int(2500 * tick.Seconds())
	perPartition := int(1000 * tick.Seconds())
	fetchMax := 50
	var hotAt10 int64
	for t := time.Duration(0); t < 20*time.Second; t += tick {
		if o.addAt > 0 && t == o.addAt {
			next := []string{"c1", "c2", "c3"}
			var na map[string][]int
			if o.cooperative {
				na = bp.AssignSticky(assign, parts, next)
			} else {
				na = bp.AssignRange(parts, next)
			}
			row.Moved = bp.Moved(assign, na)
			stop := 2 * time.Second // eager: everyone revokes everything and rejoins
			if o.cooperative {
				stop = time.Second
			}
			row.StoppedMs = int(stop.Milliseconds())
			owner := map[int]string{}
			for c, ps := range assign {
				for _, p := range ps {
					owner[p] = c
				}
			}
			for c, ps := range na {
				for _, p := range ps {
					if !o.cooperative || owner[p] != c {
						stoppedUntil[p] = t + stop
					}
					// A moved partition's new owner restarts from the last
					// commit: buffered messages of the old owner are dropped
					// and fetched again.
					if owner[p] != c {
						old := bufs[owner[p]]
						for old.Len(p) > 0 {
							old.Pop(p)
						}
						fetched[p] = committed[p]
					}
				}
			}
			assign, consumers = na, next
		}
		for p := 0; p < parts; p++ {
			logEnd[p] += rates[p] * tick.Seconds()
		}
		for _, c := range consumers {
			b := bufs[c]
			ps := assign[c]
			// fetch
			for _, p := range ps {
				if t < stoppedUntil[p] || b.Paused(p) {
					continue
				}
				avail := int64(logEnd[p]) - fetched[p]
				n := min(avail, int64(fetchMax))
				for i := int64(0); i < n; i++ {
					b.Add(p, fetched[p])
					fetched[p]++
				}
			}
			row.PeakBuffered = max(row.PeakBuffered, b.Total())
			// process: round robin over the consumer's partitions
			budget := perConsumer
			left := map[int]int{}
			for _, p := range ps {
				left[p] = perPartition
			}
			for progress := true; budget > 0 && progress; {
				progress = false
				for _, p := range ps {
					if budget == 0 {
						break
					}
					if t < stoppedUntil[p] || left[p] == 0 {
						continue
					}
					if _, ok := b.Pop(p); ok {
						committed[p]++
						left[p]--
						budget--
						progress = true
					}
				}
			}
		}
		lag := func() []int64 {
			out := make([]int64, parts)
			for p := range out {
				out[p] = bp.Lag(int64(logEnd[p]), committed[p])
			}
			return out
		}
		if t == 10*time.Second-tick {
			row.LagAt10s = lag()
			hotAt10 = row.LagAt10s[3]
		}
		if t == 20*time.Second-tick {
			row.LagAt20s = lag()
		}
	}
	row.HotLagGrowthPerS = r3(float64(row.LagAt20s[3]-hotAt10) / 10)
	for p, l := range row.LagAt20s {
		if p != 3 && l > row.MaxColdLag {
			row.MaxColdLag = l
		}
	}
	for _, c := range []string{"c1", "c2", "c3"} {
		row.Pauses += bufs[c].Pauses
	}
	return row
}

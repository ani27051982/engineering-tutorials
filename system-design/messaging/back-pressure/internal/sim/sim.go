// Package sim is a deterministic discrete-event simulation of the
// three-stage pipeline (ingest -> enrich -> write to a slow sink) on a
// virtual clock, used by the load test, the worked examples and the
// regression goldens.
//
// It drives the real code of the lesson: the entry, enrich and sink
// buffers are backpressure.Queue (or SpillQueue, or FairQueue), the writer
// is a backpressure.Limiter over a static, Vegas or gradient Limit, the
// producer's rate is a backpressure.AIMD, the edge is a TokenBucket, and
// the sink's service time is backpressure.ServiceTime. Only time is
// modelled: Poisson arrivals, fixed stage service times and a sink with
// Slots parallel writes. Nothing sleeps and nothing touches the network,
// so a 90-second overload of 32,000 messages runs in a fraction of a
// second and gives the same numbers on every run.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"container/heap"
	"fmt"
	"math"
	"math/rand/v2"
	"sort"
	"time"

	bp "tutorials/system-design/messaging/back-pressure"
)

// Strategy is how the pipeline handles more messages than the sink can take.
type Strategy string

const (
	Unbounded        Strategy = "unbounded"
	UnboundedRetries Strategy = "unbounded+retries"
	Block            Strategy = "block"
	DropNewest       Strategy = "drop-newest"
	DropOldest       Strategy = "drop-oldest"
	Sample           Strategy = "sample"
	Credits          Strategy = "credits"
	AIMD             Strategy = "aimd"
	EdgeLimit        Strategy = "edge-429"
	Spill            Strategy = "spill"
	Fair             Strategy = "fair-queue"
)

// TenantLoad is one tenant's arrival process.
type TenantLoad struct {
	Name      string        `json:"name"`
	Base      float64       `json:"base_per_s"`
	Burst     float64       `json:"burst_per_s"`
	BurstFrom time.Duration `json:"-"`
	BurstTo   time.Duration `json:"-"`
	Weight    float64       `json:"weight"`
}

// Config is one simulated run.
type Config struct {
	Name     string
	Strategy Strategy

	// Workload: Poisson arrivals at BaseRate, BurstRate between BurstFrom
	// and BurstTo, none after ArrivalsEnd; the run stops at Horizon.
	BaseRate, BurstRate             float64
	BurstFrom, BurstTo, ArrivalsEnd time.Duration
	Horizon                         time.Duration
	Tenants                         []TenantLoad // if set, replaces BaseRate and BurstRate
	Partitions                      int

	// Pipeline.
	EntryCap, StageCap     int
	IngestTime, EnrichTime time.Duration
	EnrichWorkers          int

	// Sink: Slots writes at a time, SinkBase each, slower with contention;
	// SinkSlowSlots between SinkSlowFrom and SinkSlowTo.
	SinkSlots                int
	SinkBase                 time.Duration
	Contention               float64
	SinkSlowFrom, SinkSlowTo time.Duration
	SinkSlowSlots            int
	Limit                    func() bp.Limit

	// Memory: the process crashes (out of memory) past MemLimit bytes held
	// in its buffers, loses them, and is back after RestartAfter.
	MemLimit     int64
	RestartAfter time.Duration

	// UnboundedRetries: the producer resends a message not written within
	// AckTimeout, up to MaxSends sends in all.
	AckTimeout time.Duration
	MaxSends   int

	// Credits: one credit per free entry slot, a round trip of CreditRTT
	// between the producer and the pipeline.
	CreditRTT time.Duration

	// AIMD: every 100 ms (see tick) the producer's rate grows by AIMDStep,
	// or halves when the entry queue is past AIMDMark of its capacity.
	AIMDStart, AIMDStep float64
	AIMDMin, AIMDMax    float64
	AIMDMark            float64

	// EdgeLimit: a token bucket of EdgeRate per second (per tenant with
	// EdgePerTenant); refused sends get 429 + Retry-After; the client
	// waits Retry-After plus up to EdgeJitter (or EdgeRetryDelay if it
	// ignores Retry-After) and gives up after EdgeMaxAttempts.
	EdgeRate, EdgeBurst float64
	EdgePerTenant       bool
	EdgeIgnoreRetry     bool
	EdgeRetryDelay      time.Duration
	EdgeJitter          time.Duration
	EdgeMaxAttempts     int

	// Spill: EntryCap in memory plus SpillCap on disk.
	SpillCap int

	// Fair: one queue of TenantCap per tenant, served by DRR.
	TenantCap int

	// GoodputFrom and GoodputTo bound the goodput window.
	GoodputFrom, GoodputTo time.Duration

	Seed     uint64
	Timeline time.Duration // record a timeline sample this often (0: none)
}

// Overload is the load-test workload: 500 msg/s, a 3x overload burst of
// 3,000 msg/s (three times the sink's 1,000 msg/s) from 10 s to 15 s, then
// 500 msg/s again until 40 s. The sink does 20 writes at a time, 20 ms
// each, slower when writes queue inside it. Entry buffer 2,000 (2 s at the
// sink's rate), 256 between stages (0.5 s more for the two queues), writer
// limit 20. 16 MiB of memory.
func Overload(name string, s Strategy) Config {
	return Config{
		Name: name, Strategy: s,
		BaseRate: 500, BurstRate: 3000,
		BurstFrom: 10 * time.Second, BurstTo: 15 * time.Second, ArrivalsEnd: 40 * time.Second, Horizon: 90 * time.Second,
		Partitions: 64,
		EntryCap:   2000, StageCap: 256,
		IngestTime: 200 * time.Microsecond, EnrichTime: 500 * time.Microsecond, EnrichWorkers: 2,
		SinkSlots: 20, SinkBase: 20 * time.Millisecond, Contention: 0.5,
		Limit:    func() bp.Limit { return &bp.StaticLimit{N: 20} },
		MemLimit: 16 << 20, RestartAfter: 5 * time.Second,
		AckTimeout: 2 * time.Second, MaxSends: 4,
		CreditRTT: 20 * time.Millisecond,
		AIMDStart: 1000, AIMDStep: 50, AIMDMin: 50, AIMDMax: 2000, AIMDMark: 0.25,
		EdgeRate: 1000, EdgeBurst: 500, EdgeJitter: time.Second, EdgeRetryDelay: 50 * time.Millisecond, EdgeMaxAttempts: 6,
		SpillCap:    5000,
		TenantCap:   500,
		GoodputFrom: 10 * time.Second, GoodputTo: 30 * time.Second,
		Seed: 42,
	}
}

// TenantResult is what one tenant got.
type TenantResult struct {
	Tenant       string  `json:"tenant"`
	Offered      int     `json:"offered"`
	Delivered    int     `json:"delivered"`
	DeliveredPct float64 `json:"delivered_pct"`
	P50Ms        float64 `json:"p50_ms"`
	P99Ms        float64 `json:"p99_ms"`
}

// Point is one timeline sample.
type Point struct {
	T              float64 `json:"t_s"`
	EntryDepth     int     `json:"entry"`
	EnrichDepth    int     `json:"enrich"`
	SinkQueueDepth int     `json:"sink_queue"`
	SinkInflight   int     `json:"sink_inflight"`
	SinkWaiting    int     `json:"sink_waiting"`
	Limit          int     `json:"limit"`
	Credits        int     `json:"credits,omitempty"`
	Source         int     `json:"waiting_at_source"`
	MemoryMB       float64 `json:"memory_mb"`
	DeliveredPerS  float64 `json:"delivered_per_s"`
	Rate           float64 `json:"producer_rate,omitempty"`
	Down           bool    `json:"down,omitempty"`
}

// Result is what one run measured. Latency is end to end, from the moment
// the message was created at the producer to its first write in the sink,
// so time spent waiting at the source (Block, Credits, AIMD) or between
// retries counts too.
type Result struct {
	Name          string         `json:"name"`
	Strategy      Strategy       `json:"strategy"`
	Offered       int            `json:"offered"`
	Delivered     int            `json:"delivered"`
	Lost          int            `json:"lost"`
	StillQueued   int            `json:"still_queued_at_end"`
	Duplicates    int            `json:"duplicates_written"`
	Reordered     int            `json:"reordered"`
	DropEvents    map[string]int `json:"drop_events"`
	Crashes       int            `json:"crashes"`
	GoodputPerS   float64        `json:"goodput_per_s"`
	P50Ms         float64        `json:"p50_ms"`
	P95Ms         float64        `json:"p95_ms"`
	P99Ms         float64        `json:"p99_ms"`
	PeakMemoryMB  float64        `json:"peak_memory_mb"`
	PeakSource    int            `json:"peak_waiting_at_source"`
	PeakDiskMB    float64        `json:"peak_disk_mb,omitempty"`
	RecoveredAtS  float64        `json:"recovered_at_s"` // -1: not by the end of the run
	Sends         int            `json:"sends"`
	Rejected429   int            `json:"rejected_429,omitempty"`
	LimitAvg      float64        `json:"avg_limit,omitempty"`
	LimitMin      int            `json:"min_limit,omitempty"`
	LimitMax      int            `json:"max_limit,omitempty"`
	Tenants       []TenantResult `json:"tenants,omitempty"`
	Timeline      []Point        `json:"timeline,omitempty"`
	FirstCrashAtS float64        `json:"first_crash_at_s,omitempty"`
	// LatencyByArrival is the average end-to-end latency of the messages
	// created in each timeline interval (-1: none of them was written),
	// the W of Little's law as seen by a message that arrives then.
	LatencyByArrival []float64 `json:"avg_latency_by_arrival_ms,omitempty"`
}

// ---------------------------------------------------------------------------
// event queue

type event struct {
	at  time.Duration
	seq uint64
	fn  func()
}

type eventHeap []*event

func (h eventHeap) Len() int { return len(h) }
func (h eventHeap) Less(i, j int) bool {
	if h[i].at != h[j].at {
		return h[i].at < h[j].at
	}
	return h[i].seq < h[j].seq
}
func (h eventHeap) Swap(i, j int) { h[i], h[j] = h[j], h[i] }
func (h *eventHeap) Push(x any)   { *h = append(*h, x.(*event)) }
func (h *eventHeap) Pop() any {
	old := *h
	n := len(old)
	e := old[n-1]
	*h = old[:n-1]
	return e
}

// ---------------------------------------------------------------------------
// the pipeline

type msg struct {
	id      uint64
	tenant  int
	part    int
	seq     uint64
	created time.Duration
	send    int
}

// entry is the first buffer, whatever its type.
type entry interface {
	offer(m msg) (bp.OfferResult, msg)
	poll() (msg, bool)
	len() int    // everything queued, disk included
	memLen() int // in memory
	full() bool  // a Block offer would be refused
	items() []msg
}

type queueEntry struct{ q *bp.Queue[msg] }

func (e queueEntry) offer(m msg) (bp.OfferResult, msg) { return e.q.Offer(m) }
func (e queueEntry) poll() (msg, bool)                 { return e.q.Poll() }
func (e queueEntry) len() int                          { return e.q.Len() }
func (e queueEntry) memLen() int                       { return e.q.Len() }
func (e queueEntry) full() bool                        { return e.q.Full() }
func (e queueEntry) items() []msg                      { return e.q.Items() }

type spillEntry struct {
	q       *bp.SpillQueue
	tenants []string
}

func (e spillEntry) offer(m msg) (bp.OfferResult, msg) {
	res, _ := e.q.Offer(bp.Message{ID: m.id, Tenant: e.tenants[m.tenant], Partition: m.part, Seq: m.seq,
		Created: bp.Epoch.Add(m.created), Attempt: m.send})
	return res, msg{}
}
func (e spillEntry) poll() (msg, bool) {
	bm, ok := e.q.Poll()
	if !ok {
		return msg{}, false
	}
	t := sort.SearchStrings(e.tenants, bm.Tenant)
	return msg{id: bm.ID, tenant: t, part: bm.Partition, seq: bm.Seq, created: bm.Created.Sub(bp.Epoch), send: bm.Attempt}, true
}
func (e spillEntry) len() int     { return e.q.Len() }
func (e spillEntry) memLen() int  { return e.q.MemLen() }
func (e spillEntry) full() bool   { return false }
func (e spillEntry) items() []msg { return nil }

type fairEntry struct {
	q       *bp.FairQueue[msg]
	tenants []string
}

func (e fairEntry) offer(m msg) (bp.OfferResult, msg) {
	return e.q.Offer(e.tenants[m.tenant], m), msg{}
}
func (e fairEntry) poll() (msg, bool) {
	m, _, ok := e.q.Poll()
	return m, ok
}
func (e fairEntry) len() int     { return e.q.Len() }
func (e fairEntry) memLen() int  { return e.q.Len() }
func (e fairEntry) full() bool   { return false }
func (e fairEntry) items() []msg { return nil }

type worker struct {
	busy bool
	cur  msg  // being processed while busy
	held *msg // finished, waiting for room downstream
}

type sinkReq struct {
	m        msg
	sentAt   time.Duration
	inflight int
}

type engine struct {
	cfg     Config
	tenants []string
	rng     *rand.Rand // arrivals and keys: the same for every strategy
	jitter  *rand.Rand // client retry jitter
	h       eventHeap
	seq     uint64
	now     time.Duration
	gen     int // bumped by a crash; stale events are ignored

	entry   entry
	enrichQ *bp.Queue[msg]
	sinkQ   *bp.Queue[msg]
	ingestW []worker
	enrichW []worker
	// Workers blocked on a full queue, in the order they blocked, so they
	// go on in that order (like goroutines blocked on a channel send) and
	// do not reorder messages.
	ingestBlocked []*worker
	enrichBlocked []*worker
	limiter       *bp.Limiter
	sinkWait      []sinkReq
	sinkBusy      int
	running       map[uint64]int // messages being written by the sink
	down          bool

	source         []msg // waiting at the producer (durable: not this process's memory)
	wire           int   // credits: messages on the network
	credits        int   // credits: what the producer may still send
	pendingCredits int   // credits: granted, on their way back
	aimd           *bp.AIMD
	nextSend       time.Duration
	sendArmed      bool
	edge           []*bp.TokenBucket
	orbit          int // edge: messages waiting to retry after a 429
	spillStore     *bp.MemStore

	nextID    uint64
	seqs      []uint64
	delivered map[uint64]bool
	sends     map[uint64]int
	lastSeq   []uint64
	seen      []bool

	res        Result
	lat        []float64
	latTenant  [][]float64
	offTenant  []int
	delTenant  []int
	goodput    int
	peakMem    int
	peakDisk   int
	inInterval int
	limitSum   float64
	limitN     int
	arrSum     []float64
	arrN       []int
}

func (e *engine) at(t time.Duration, fn func()) {
	if t < e.now {
		t = e.now
	}
	e.seq++
	heap.Push(&e.h, &event{at: t, seq: e.seq, fn: fn})
}

func (e *engine) after(d time.Duration, fn func()) { e.at(e.now+d, fn) }

// live wraps fn so it does nothing if a crash happened since it was scheduled.
func (e *engine) live(fn func()) func() {
	g := e.gen
	return func() {
		if g == e.gen {
			fn()
		}
	}
}

func (e *engine) slots() int {
	if e.cfg.SinkSlowSlots > 0 && e.now >= e.cfg.SinkSlowFrom && e.now < e.cfg.SinkSlowTo {
		return e.cfg.SinkSlowSlots
	}
	return e.cfg.SinkSlots
}

func (e *engine) buildPipeline() {
	c := e.cfg
	pol, stagePol := bp.Block, bp.Block
	switch c.Strategy {
	case Unbounded, UnboundedRetries:
		pol, stagePol = bp.Unbounded, bp.Unbounded
	case DropNewest, EdgeLimit:
		pol = bp.DropNewest
	case DropOldest:
		pol = bp.DropOldest
	case Sample:
		pol = bp.Sample
	}
	switch c.Strategy {
	case Spill:
		e.spillStore = bp.NewMemStore()
		e.entry = spillEntry{q: bp.NewSpillQueue(c.EntryCap, c.SpillCap, e.spillStore), tenants: e.tenants}
	case Fair:
		w := map[string]float64{}
		for _, t := range c.Tenants {
			w[t.Name] = t.Weight
		}
		e.entry = fairEntry{q: bp.NewFairQueue[msg](c.TenantCap, w), tenants: e.tenants}
	default:
		e.entry = queueEntry{q: bp.NewQueue[msg](bp.QueueConfig{Name: "entry", Capacity: c.EntryCap, Policy: pol})}
	}
	e.enrichQ = bp.NewQueue[msg](bp.QueueConfig{Name: "enrich", Capacity: c.StageCap, Policy: stagePol})
	e.sinkQ = bp.NewQueue[msg](bp.QueueConfig{Name: "sink", Capacity: c.StageCap, Policy: stagePol})
	e.ingestW = make([]worker, 1)
	e.enrichW = make([]worker, c.EnrichWorkers)
	e.ingestBlocked, e.enrichBlocked = nil, nil
	e.limiter = bp.NewLimiter(c.Limit())
	e.sinkWait, e.sinkBusy, e.running = nil, 0, map[uint64]int{}
}

// memory is the messages this process holds in its buffers and workers.
func (e *engine) memory() int {
	n := e.entry.memLen() + e.enrichQ.Len() + e.sinkQ.Len() + e.limiter.Inflight()
	for _, ws := range [][]worker{e.ingestW, e.enrichW} {
		for _, w := range ws {
			if w.busy {
				n++
			}
			if w.held != nil {
				n++
			}
		}
	}
	return n
}

func (e *engine) checkMemory() {
	if e.down {
		return
	}
	n := e.memory()
	if n > e.peakMem {
		e.peakMem = n
	}
	if e.spillStore != nil && e.spillStore.Len() > e.peakDisk {
		e.peakDisk = e.spillStore.Len()
	}
	if e.cfg.MemLimit > 0 && int64(n)*bp.MessageBytes > e.cfg.MemLimit {
		e.crash(n)
	}
}

// crash: out of memory. Everything in the process is lost; it restarts
// empty after RestartAfter.
func (e *engine) crash(n int) {
	e.res.Crashes++
	if e.res.Crashes == 1 {
		e.res.FirstCrashAtS = round3(e.now.Seconds())
	}
	e.res.DropEvents["lost_in_crash"] += n
	e.gen++
	e.down = true
	e.after(e.cfg.RestartAfter, func() {
		e.down = false
		e.buildPipeline()
		e.pump()
	})
}

func (e *engine) drop(reason string) { e.res.DropEvents[reason]++ }

// offer hands m to the entry queue and reports whether it got in (Full
// leaves it with the caller).
func (e *engine) offer(m msg) bp.OfferResult {
	e.res.Sends++ // also when nobody is there to take it: the client did send it
	if e.down {
		e.drop("refused_while_down")
		return bp.DroppedNewest
	}
	res, _ := e.entry.offer(m)
	switch res {
	case bp.AcceptedDroppedOldest:
		e.drop("dropped_oldest")
	case bp.DroppedNewest:
		e.drop("dropped_newest")
	case bp.Sampled:
		e.drop("sampled_out")
	}
	if res.Admitted() {
		e.tryIngest()
	}
	e.checkMemory()
	return res
}

func (e *engine) tryIngest() {
	if e.down {
		return
	}
	freed := false
	for i := range e.ingestW {
		w := &e.ingestW[i]
		if w.busy || w.held != nil {
			continue
		}
		m, ok := e.entry.poll()
		if !ok {
			break
		}
		freed = true
		w.busy, w.cur = true, m
		e.after(e.cfg.IngestTime, e.live(func() { e.ingestDone(w, m) }))
	}
	if freed {
		e.entrySpace()
	}
}

func (e *engine) ingestDone(w *worker, m msg) {
	w.busy = false
	if res, _ := e.enrichQ.Offer(m); res == bp.Full {
		w.held = &m
		e.ingestBlocked = append(e.ingestBlocked, w)
		return
	}
	e.tryEnrich()
	e.tryIngest()
}

func (e *engine) tryEnrich() {
	if e.down {
		return
	}
	freed := false
	for i := range e.enrichW {
		w := &e.enrichW[i]
		if w.busy || w.held != nil {
			continue
		}
		m, ok := e.enrichQ.Poll()
		if !ok {
			break
		}
		freed = true
		w.busy, w.cur = true, m
		e.after(e.cfg.EnrichTime, e.live(func() { e.enrichDone(w, m) }))
	}
	if freed {
		// Room in the enrich queue: blocked ingest workers go on, oldest first.
		e.ingestBlocked = unblock(e.ingestBlocked, e.enrichQ)
		e.tryIngest()
	}
}

func (e *engine) enrichDone(w *worker, m msg) {
	w.busy = false
	if res, _ := e.sinkQ.Offer(m); res == bp.Full {
		w.held = &m
		e.enrichBlocked = append(e.enrichBlocked, w)
		return
	}
	e.tryWrite()
	e.tryEnrich()
}

func (e *engine) tryWrite() {
	if e.down {
		return
	}
	freed := false
	for e.sinkQ.Len() > 0 {
		inflight, ok := e.limiter.TryAcquire()
		if !ok {
			break
		}
		m, _ := e.sinkQ.Poll()
		freed = true
		e.sinkWait = append(e.sinkWait, sinkReq{m: m, sentAt: e.now, inflight: inflight})
	}
	e.sinkStart()
	if freed {
		e.enrichBlocked = unblock(e.enrichBlocked, e.sinkQ)
		e.tryEnrich()
	}
}

// unblock hands the held messages of blocked workers to q in the order
// the workers blocked, and returns the workers still blocked.
func unblock(blocked []*worker, q *bp.Queue[msg]) []*worker {
	for len(blocked) > 0 {
		w := blocked[0]
		if res, _ := q.Offer(*w.held); res == bp.Full {
			break
		}
		w.held = nil
		blocked = blocked[1:]
	}
	return blocked
}

func (e *engine) sinkStart() {
	for e.sinkBusy < e.slots() && len(e.sinkWait) > 0 {
		r := e.sinkWait[0]
		e.sinkWait = e.sinkWait[1:]
		e.sinkBusy++
		e.running[r.m.id]++
		d := bp.ServiceTime(e.cfg.SinkBase, e.cfg.Contention, len(e.sinkWait), e.slots())
		e.after(d, e.live(func() { e.sinkDone(r) }))
	}
}

func (e *engine) sinkDone(r sinkReq) {
	e.sinkBusy--
	if e.running[r.m.id]--; e.running[r.m.id] == 0 {
		delete(e.running, r.m.id)
	}
	e.limiter.Release(r.inflight, e.now-r.sentAt, false)
	e.deliver(r.m)
	e.sinkStart()
	e.tryWrite()
}

func (e *engine) deliver(m msg) {
	e.inInterval++
	if e.delivered[m.id] {
		e.res.Duplicates++
		return
	}
	e.delivered[m.id] = true
	e.res.Delivered++
	ms := float64(e.now-m.created) / float64(time.Millisecond)
	e.lat = append(e.lat, ms)
	e.latTenant[m.tenant] = append(e.latTenant[m.tenant], ms)
	e.delTenant[m.tenant]++
	if e.now >= e.cfg.GoodputFrom && e.now < e.cfg.GoodputTo {
		e.goodput++
	}
	if e.cfg.Timeline > 0 {
		i := int(m.created / e.cfg.Timeline)
		for len(e.arrN) <= i {
			e.arrN, e.arrSum = append(e.arrN, 0), append(e.arrSum, 0)
		}
		e.arrN[i]++
		e.arrSum[i] += ms
	}
	k := e.keyIndex(m.tenant, m.part)
	if e.seen[k] && m.seq < e.lastSeq[k] {
		e.res.Reordered++
	} else {
		e.lastSeq[k], e.seen[k] = m.seq, true
	}
}

// ---------------------------------------------------------------------------
// the producer

// keyIndex: order is kept per (tenant, partition), since keys belong to a
// tenant; two tenants' messages on one partition have no order between them.
func (e *engine) keyIndex(tenant, part int) int { return tenant*e.cfg.Partitions + part }

func (e *engine) rate(t TenantLoad) float64 {
	if e.now >= t.BurstFrom && e.now < t.BurstTo {
		return t.Burst
	}
	return t.Base
}

func (e *engine) arrivals(ti int, t TenantLoad) {
	r := e.rate(t)
	if r <= 0 {
		return
	}
	next := e.now + time.Duration(e.rng.ExpFloat64()/r*float64(time.Second))
	if next >= e.cfg.ArrivalsEnd {
		return
	}
	e.at(next, func() {
		e.newMessage(ti)
		e.arrivals(ti, t)
	})
}

func (e *engine) newMessage(ti int) {
	e.nextID++
	p := e.rng.IntN(e.cfg.Partitions)
	k := e.keyIndex(ti, p)
	e.seqs[k]++
	m := msg{id: e.nextID, tenant: ti, part: p, seq: e.seqs[k], created: e.now}
	e.res.Offered++
	e.offTenant[ti]++
	switch e.cfg.Strategy {
	case Block, Credits, AIMD:
		e.source = append(e.source, m)
		if len(e.source) > e.res.PeakSource {
			e.res.PeakSource = len(e.source)
		}
		e.pump()
	case EdgeLimit:
		e.edgeSend(m, 1)
	case UnboundedRetries:
		e.sends[m.id] = 1
		e.offer(m)
		e.ackCheck(m)
	default:
		e.offer(m)
	}
}

// ackCheck resends m if it has not been written within AckTimeout.
func (e *engine) ackCheck(m msg) {
	e.after(e.cfg.AckTimeout, func() {
		if e.delivered[m.id] || e.sends[m.id] >= e.cfg.MaxSends {
			return
		}
		e.sends[m.id]++
		c := m
		c.send = e.sends[m.id] - 1
		e.drop("client_timeout_resend")
		e.offer(c)
		e.ackCheck(c)
	})
}

// pump moves messages waiting at the source into the pipeline as far as
// the strategy allows.
func (e *engine) pump() {
	if e.down {
		return
	}
	switch e.cfg.Strategy {
	case Block:
		for len(e.source) > 0 && !e.entry.full() {
			m := e.source[0]
			e.source = e.source[1:]
			e.offer(m)
		}
	case Credits:
		for len(e.source) > 0 && e.credits > 0 {
			m := e.source[0]
			e.source = e.source[1:]
			e.credits--
			e.wire++
			e.after(e.cfg.CreditRTT/2, func() {
				e.wire--
				if res := e.offer(m); res == bp.Full {
					panic("sim: credits let a message into a full entry queue")
				}
			})
		}
	case AIMD:
		if len(e.source) == 0 || e.sendArmed {
			return
		}
		e.sendArmed = true
		e.at(max(e.now, e.nextSend), e.aimdSend)
	}
}

func (e *engine) aimdSend() {
	e.sendArmed = false
	if e.down || len(e.source) == 0 {
		return
	}
	if e.entry.full() {
		return // entrySpace calls pump again
	}
	m := e.source[0]
	e.source = e.source[1:]
	e.offer(m)
	e.nextSend = e.now + time.Duration(float64(time.Second)/e.aimd.Rate)
	e.pump()
}

// entrySpace is called when the entry queue has given up messages.
func (e *engine) entrySpace() {
	switch e.cfg.Strategy {
	case Block, AIMD:
		e.pump()
	case Credits:
		// request(n): every slot freed in the entry queue goes back to the
		// producer as a credit, which arrives half a round trip later.
		// Invariant: credits + credits on the way back + messages on the
		// wire + entry depth = entry capacity, so the entry never overflows.
		freed := e.cfg.EntryCap - e.entry.len() - e.wire - e.credits - e.pendingCredits
		if freed <= 0 {
			return
		}
		e.pendingCredits += freed
		e.after(e.cfg.CreditRTT/2, func() {
			e.pendingCredits -= freed
			e.credits += freed
			e.pump()
		})
	}
}

func (e *engine) bucket(ti int) *bp.TokenBucket {
	if e.cfg.EdgePerTenant {
		return e.edge[ti]
	}
	return e.edge[0]
}

// edgeSend is one HTTP request through the edge rate limiter.
func (e *engine) edgeSend(m msg, attempt int) {
	ok, wait := e.bucket(m.tenant).Allow(bp.Epoch.Add(e.now), 1)
	if ok {
		e.offer(m)
		return
	}
	e.res.Rejected429++
	if attempt >= e.cfg.EdgeMaxAttempts {
		e.drop("gave_up_after_429")
		return
	}
	d := e.cfg.EdgeRetryDelay
	if !e.cfg.EdgeIgnoreRetry {
		d = time.Duration(bp.RetryAfterSeconds(wait))*time.Second + time.Duration(e.jitter.Float64()*float64(e.cfg.EdgeJitter))
	}
	e.orbit++
	e.after(d, func() {
		e.orbit--
		e.edgeSend(m, attempt+1)
	})
}

// ---------------------------------------------------------------------------
// running

func (e *engine) backlog() int {
	return len(e.source) + e.wire + e.orbit + e.entry.len() + e.memory() - e.entry.memLen()
}

func (e *engine) tick(interval time.Duration, lastT *time.Duration) {
	e.after(100*time.Millisecond, func() {
		if e.res.RecoveredAtS < 0 && e.now >= e.cfg.BurstTo && e.backlog() < 100 {
			e.res.RecoveredAtS = round3(e.now.Seconds())
		}
		if e.aimd != nil {
			congested := !e.down && float64(e.entry.len()) >= e.cfg.AIMDMark*float64(e.cfg.EntryCap)
			e.aimd.Update(congested)
		}
		if !e.down && e.now >= e.cfg.BurstFrom && e.now <= e.cfg.ArrivalsEnd {
			l := e.limiter.Current()
			e.limitSum += float64(l)
			e.limitN++
			if e.res.LimitMin == 0 || l < e.res.LimitMin {
				e.res.LimitMin = l
			}
			if l > e.res.LimitMax {
				e.res.LimitMax = l
			}
		}
		if interval > 0 && e.now-*lastT >= interval-time.Microsecond {
			e.res.Timeline = append(e.res.Timeline, e.point(e.now-*lastT))
			*lastT = e.now
		}
		e.sinkStart() // the sink's slots may have changed
		if e.now < e.cfg.Horizon {
			e.tick(interval, lastT)
		}
	})
}

func (e *engine) point(dt time.Duration) Point {
	p := Point{T: round3(e.now.Seconds()), Source: len(e.source) + e.orbit + e.wire, Down: e.down,
		DeliveredPerS: round3(float64(e.inInterval) / dt.Seconds())}
	e.inInterval = 0
	if !e.down {
		p.EntryDepth, p.EnrichDepth, p.SinkQueueDepth = e.entry.len(), e.enrichQ.Len(), e.sinkQ.Len()
		p.SinkInflight, p.SinkWaiting, p.Limit = e.limiter.Inflight(), len(e.sinkWait), e.limiter.Current()
		p.MemoryMB = round3(float64(e.memory()*bp.MessageBytes) / (1 << 20))
	}
	if e.cfg.Strategy == Credits {
		p.Credits = e.credits
	}
	if e.aimd != nil {
		p.Rate = round3(e.aimd.Rate)
	}
	return p
}

// Run simulates one configuration.
func Run(cfg Config) Result {
	if len(cfg.Tenants) == 0 {
		cfg.Tenants = []TenantLoad{{Name: "default", Base: cfg.BaseRate, Burst: cfg.BurstRate, BurstFrom: cfg.BurstFrom, BurstTo: cfg.BurstTo, Weight: 1}}
	}
	e := &engine{cfg: cfg, rng: rand.New(rand.NewPCG(cfg.Seed, 0x9e3779b97f4a7c15)), jitter: rand.New(rand.NewPCG(cfg.Seed, 7)),
		delivered: map[uint64]bool{}, sends: map[uint64]int{}}
	for _, t := range cfg.Tenants {
		e.tenants = append(e.tenants, t.Name)
	}
	keys := len(cfg.Tenants) * cfg.Partitions
	e.seqs, e.lastSeq, e.seen = make([]uint64, keys), make([]uint64, keys), make([]bool, keys)
	if !sort.StringsAreSorted(e.tenants) {
		panic("sim: tenants must be listed in name order")
	}
	e.latTenant = make([][]float64, len(e.tenants))
	e.offTenant = make([]int, len(e.tenants))
	e.delTenant = make([]int, len(e.tenants))
	e.res = Result{Name: cfg.Name, Strategy: cfg.Strategy, DropEvents: map[string]int{}, RecoveredAtS: -1}
	e.buildPipeline()
	if cfg.Strategy == Credits {
		e.credits = cfg.EntryCap
	}
	if cfg.Strategy == AIMD {
		e.aimd = bp.NewAIMD(cfg.AIMDStart, cfg.AIMDMin, cfg.AIMDMax, cfg.AIMDStep, 0.5)
	}
	if cfg.Strategy == EdgeLimit {
		n := 1
		if cfg.EdgePerTenant {
			n = len(cfg.Tenants)
		}
		for i := 0; i < n; i++ {
			e.edge = append(e.edge, bp.NewTokenBucket(cfg.EdgeRate, cfg.EdgeBurst))
		}
	}
	for i, t := range cfg.Tenants {
		e.arrivals(i, t)
	}
	var lastT time.Duration
	e.tick(cfg.Timeline, &lastT)
	for len(e.h) > 0 {
		ev := heap.Pop(&e.h).(*event)
		if ev.at > cfg.Horizon {
			break
		}
		e.now = ev.at
		ev.fn()
	}
	return e.finish()
}

func (e *engine) finish() Result {
	r := e.res
	pending := map[uint64]bool{}
	for _, m := range e.source {
		pending[m.id] = true
	}
	if !e.down {
		for _, m := range e.entry.items() {
			pending[m.id] = true
		}
		for _, m := range e.enrichQ.Items() {
			pending[m.id] = true
		}
		for _, m := range e.sinkQ.Items() {
			pending[m.id] = true
		}
		for _, sr := range e.sinkWait {
			pending[sr.m.id] = true
		}
		for id := range e.running {
			pending[id] = true
		}
		for _, ws := range [][]worker{e.ingestW, e.enrichW} {
			for _, w := range ws {
				if w.busy {
					pending[w.cur.id] = true
				}
				if w.held != nil {
					pending[w.held.id] = true
				}
			}
		}
	}
	for id := range pending {
		if !e.delivered[id] {
			r.StillQueued++
		}
	}
	if e.entry.items() == nil && !e.down { // spill and fair queues do not list items
		r.StillQueued += e.entry.len()
	}
	r.StillQueued += e.orbit + e.wire
	r.Lost = r.Offered - r.Delivered - r.StillQueued
	window := (e.cfg.GoodputTo - e.cfg.GoodputFrom).Seconds()
	r.GoodputPerS = round3(float64(e.goodput) / window)
	r.P50Ms = round3(bp.Percentile(e.lat, 50))
	r.P95Ms = round3(bp.Percentile(e.lat, 95))
	r.P99Ms = round3(bp.Percentile(e.lat, 99))
	r.PeakMemoryMB = round3(float64(e.peakMem*bp.MessageBytes) / (1 << 20))
	r.PeakDiskMB = round3(float64(e.peakDisk*bp.MessageBytes) / (1 << 20))
	if e.limitN > 0 {
		r.LimitAvg = round3(e.limitSum / float64(e.limitN))
	}
	for i := range e.arrN {
		w := -1.0
		if e.arrN[i] > 0 {
			w = round3(e.arrSum[i] / float64(e.arrN[i]))
		}
		r.LatencyByArrival = append(r.LatencyByArrival, w)
	}
	if len(e.tenants) > 1 {
		for i, t := range e.tenants {
			tr := TenantResult{Tenant: t, Offered: e.offTenant[i], Delivered: e.delTenant[i]}
			if tr.Offered > 0 {
				tr.DeliveredPct = round3(100 * float64(tr.Delivered) / float64(tr.Offered))
			}
			tr.P50Ms = round3(bp.Percentile(e.latTenant[i], 50))
			tr.P99Ms = round3(bp.Percentile(e.latTenant[i], 99))
			r.Tenants = append(r.Tenants, tr)
		}
	}
	return r
}

func round3(x float64) float64 { return math.Round(x*1000) / 1000 }

// RunAll runs every configuration in order.
func RunAll(cfgs []Config) []Result {
	out := make([]Result, len(cfgs))
	for i, c := range cfgs {
		out[i] = Run(c)
	}
	return out
}

// String is a one-line summary, handy in tests.
func (r Result) String() string {
	return fmt.Sprintf("%s: delivered %d of %d, lost %d, dup %d, reordered %d, goodput %.0f/s, p50 %.0f p95 %.0f p99 %.0f ms, mem %.1f MB, source %d, recovered %.1f s",
		r.Name, r.Delivered, r.Offered, r.Lost, r.Duplicates, r.Reordered, r.GoodputPerS, r.P50Ms, r.P95Ms, r.P99Ms, r.PeakMemoryMB, r.PeakSource, r.RecoveredAtS)
}

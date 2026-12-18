// The network between nodes: one-way latency that depends on where the two
// nodes are (same zone, another zone, another region), random jitter, a
// bandwidth per link (a big snapshot takes a while to send), FIFO order
// per link (like a TCP connection), and partitions that drop messages.
// Every byte sent is counted per pair of regions, which is how the lesson
// shows what cascading replication saves on the cross-region link.
//
// Author: Animesh Kumar Dubey

package repl

import (
	"math"
	"math/rand/v2"
	"sort"
	"time"
)

// LinkSpec describes one kind of link.
type LinkSpec struct {
	Latency   time.Duration // one-way base latency
	Jitter    time.Duration // mean of an exponential extra delay
	Bandwidth float64       // bytes per second (0: unlimited)
}

// NetConfig gives the link kinds. Zero values get the defaults below.
type NetConfig struct {
	SameZone    LinkSpec // 0.1 ms + 0.05 ms jitter, 1.25 GB/s
	CrossZone   LinkSpec // 0.5 ms + 0.25 ms jitter, 1.25 GB/s
	CrossRegion LinkSpec // 35 ms + 2 ms jitter, 100 MB/s
}

// DefaultNet is a typical cloud: 10 Gbit/s inside a region, a 70 ms round
// trip between regions.
func DefaultNet() NetConfig {
	return NetConfig{
		SameZone:    LinkSpec{Latency: 100 * time.Microsecond, Jitter: 50 * time.Microsecond, Bandwidth: 1.25e9},
		CrossZone:   LinkSpec{Latency: 500 * time.Microsecond, Jitter: 250 * time.Microsecond, Bandwidth: 1.25e9},
		CrossRegion: LinkSpec{Latency: 35 * time.Millisecond, Jitter: 2 * time.Millisecond, Bandwidth: 100e6},
	}
}

func (n NetConfig) withDefaults() NetConfig {
	d := DefaultNet()
	if n.SameZone == (LinkSpec{}) {
		n.SameZone = d.SameZone
	}
	if n.CrossZone == (LinkSpec{}) {
		n.CrossZone = d.CrossZone
	}
	if n.CrossRegion == (LinkSpec{}) {
		n.CrossRegion = d.CrossRegion
	}
	return n
}

type linkState struct {
	busyUntil    time.Time // the link is sending earlier bytes until then
	lastDelivery time.Time // FIFO: never deliver before the previous message
}

type place struct{ zone, region string }

type network struct {
	cfg     NetConfig
	sched   *Sched
	rng     *rand.Rand
	places  map[string]place
	links   map[[2]string]*linkState
	cut     map[[2]string]bool // partitioned pairs (both directions stored)
	bytes   map[[2]string]uint64
	egress  map[string]uint64 // bytes sent per node
	dropped int
}

func newNetwork(cfg NetConfig, s *Sched, rng *rand.Rand) *network {
	return &network{cfg: cfg.withDefaults(), sched: s, rng: rng, places: map[string]place{},
		links: map[[2]string]*linkState{}, cut: map[[2]string]bool{}, bytes: map[[2]string]uint64{},
		egress: map[string]uint64{}}
}

func (n *network) spec(a, b string) LinkSpec {
	pa, pb := n.places[a], n.places[b]
	switch {
	case pa.region != pb.region:
		return n.cfg.CrossRegion
	case pa.zone != pb.zone:
		return n.cfg.CrossZone
	default:
		return n.cfg.SameZone
	}
}

// reachable reports whether a message from a to b would get through now.
func (n *network) reachable(a, b string) bool { return !n.cut[[2]string{a, b}] }

// send schedules deliver at the arrival time of a message of size bytes
// from a to b. A message is dropped if the pair is partitioned when it is
// sent or when it would arrive; the receiver checks that it is up.
func (n *network) send(a, b string, size uint64, deliver func()) time.Time {
	if !n.reachable(a, b) {
		n.dropped++
		return time.Time{}
	}
	sp := n.spec(a, b)
	key := [2]string{a, b}
	ls := n.links[key]
	if ls == nil {
		ls = &linkState{}
		n.links[key] = ls
	}
	now := n.sched.Now()
	startTx := now
	if ls.busyUntil.After(startTx) {
		startTx = ls.busyUntil
	}
	tx := time.Duration(0)
	if sp.Bandwidth > 0 {
		tx = time.Duration(float64(size) / sp.Bandwidth * float64(time.Second))
	}
	ls.busyUntil = startTx.Add(tx)
	jitter := time.Duration(0)
	if sp.Jitter > 0 {
		jitter = time.Duration(-math.Log(1-n.rng.Float64()) * float64(sp.Jitter))
	}
	at := ls.busyUntil.Add(sp.Latency + jitter)
	if at.Before(ls.lastDelivery) {
		at = ls.lastDelivery
	}
	ls.lastDelivery = at
	n.bytes[[2]string{n.places[a].region, n.places[b].region}] += size
	n.egress[a] += size
	n.sched.At(at, func() {
		if !n.reachable(a, b) {
			n.dropped++
			return
		}
		deliver()
	})
	return at
}

// partition cuts every link between a and each of others, both ways.
func (n *network) partition(a string, others []string) {
	for _, b := range others {
		n.cut[[2]string{a, b}] = true
		n.cut[[2]string{b, a}] = true
	}
}

func (n *network) heal() { n.cut = map[[2]string]bool{} }

// RegionBytes is how many bytes went from one region to another.
type RegionBytes struct {
	From  string `json:"from"`
	To    string `json:"to"`
	Bytes uint64 `json:"bytes"`
}

func (n *network) regionBytes() []RegionBytes {
	out := make([]RegionBytes, 0, len(n.bytes))
	for k, v := range n.bytes {
		out = append(out, RegionBytes{From: k[0], To: k[1], Bytes: v})
	}
	sort.Slice(out, func(i, j int) bool {
		if out[i].From != out[j].From {
			return out[i].From < out[j].From
		}
		return out[i].To < out[j].To
	})
	return out
}

// Cluster membership: a gossip heartbeat failure detector. Every member
// bumps its own heartbeat counter each round and sends its whole table to a
// few random peers; a member whose counter has not gone up for SuspectAfter
// is suspected, and for DeadAfter is dead. The coordinator acts only on a
// majority verdict, so in a group of three or more one member with a bad
// network link cannot get a healthy node removed. (In a group of two the
// only observer decides alone.)
//
// Author: Animesh Kumar Dubey

package dcache

import (
	"math/rand/v2"
	"sort"
	"time"
)

// MemberState is what an observer believes about a member.
type MemberState int

const (
	// Alive: its heartbeat went up recently.
	Alive MemberState = iota
	// Suspect: no news for SuspectAfter. Not acted on yet; a late
	// heartbeat clears it (most suspicions are a slow network, not a
	// crash).
	Suspect
	// Dead: no news for DeadAfter. With a majority of observers agreeing,
	// the coordinator removes the member from the map.
	Dead
)

// String implements fmt.Stringer.
func (s MemberState) String() string { return [...]string{"alive", "suspect", "dead"}[s] }

// GossipConfig tunes the failure detector.
type GossipConfig struct {
	// Fanout is how many random peers each member gossips to per round
	// (default 2). Information reaches everyone in about log(N)/log(1+Fanout)
	// rounds.
	Fanout int
	// SuspectAfter and DeadAfter are the silences after which a member is
	// suspected and declared dead (defaults 1 s and 2 s). They trade
	// detection time against false positives: a shorter DeadAfter removes a
	// crashed node sooner but also removes healthy nodes behind a slow or
	// lossy link.
	SuspectAfter time.Duration
	DeadAfter    time.Duration
	// LossRate drops this share of gossip messages (for experiments).
	LossRate float64
	// Seed makes peer selection and loss reproducible.
	Seed uint64
}

func (c GossipConfig) withDefaults() GossipConfig {
	if c.Fanout < 1 {
		c.Fanout = 2
	}
	if c.SuspectAfter <= 0 {
		c.SuspectAfter = time.Second
	}
	if c.DeadAfter <= 0 {
		c.DeadAfter = 2 * time.Second
	}
	return c
}

// view is one member's heartbeat table.
type view struct {
	hb      map[string]uint64
	heardAt map[string]time.Time
}

// Gossip simulates the gossip protocol among members on a virtual clock:
// Tick is one gossip round. A real deployment runs the same exchange over
// UDP every interval (Cassandra gossips every second; Serf and memberlist
// use SWIM, which adds indirect probes before suspecting).
//
// Gossip is not safe for concurrent use.
type Gossip struct {
	cfg      GossipConfig
	rng      *rand.Rand
	members  []string
	up       map[string]bool
	views    map[string]*view
	Messages int // gossip messages sent
	Dropped  int // lost to LossRate or to a down receiver
}

// NewGossip starts a group in which every member has just heard from
// every other at now.
func NewGossip(members []string, cfg GossipConfig, now time.Time) *Gossip {
	cfg = cfg.withDefaults()
	g := &Gossip{cfg: cfg, rng: rand.New(rand.NewPCG(cfg.Seed, 0x6055)), up: map[string]bool{}, views: map[string]*view{}}
	for _, m := range members {
		g.Add(m, now)
	}
	return g
}

// Add makes name a member (a joining node), known to everyone at now.
func (g *Gossip) Add(name string, now time.Time) {
	if _, ok := g.views[name]; ok {
		g.up[name] = true
		return
	}
	g.members = append(g.members, name)
	sort.Strings(g.members)
	g.up[name] = true
	v := &view{hb: map[string]uint64{}, heardAt: map[string]time.Time{}}
	for _, m := range g.members {
		v.heardAt[m] = now
		if other, ok := g.views[m]; ok {
			v.hb[m] = other.hb[m]
			other.heardAt[name] = now
		}
	}
	g.views[name] = v
}

// SetUp marks a member reachable or not: a crashed or partitioned member
// neither sends nor receives gossip.
func (g *Gossip) SetUp(name string, up bool) { g.up[name] = up }

// Members returns every member, sorted.
func (g *Gossip) Members() []string { return append([]string(nil), g.members...) }

// Tick runs one gossip round at now.
func (g *Gossip) Tick(now time.Time) {
	for _, m := range g.members {
		if !g.up[m] {
			continue
		}
		v := g.views[m]
		v.hb[m]++
		v.heardAt[m] = now
		peers := make([]string, 0, len(g.members)-1)
		for _, p := range g.members {
			if p != m {
				peers = append(peers, p)
			}
		}
		g.rng.Shuffle(len(peers), func(i, j int) { peers[i], peers[j] = peers[j], peers[i] })
		for _, p := range peers[:min(g.cfg.Fanout, len(peers))] {
			g.Messages++
			if !g.up[p] || g.rng.Float64() < g.cfg.LossRate {
				g.Dropped++
				continue
			}
			g.merge(v, g.views[p], now)
		}
	}
}

// merge takes every counter that went up; that is the only way a member
// learns that another is alive (counters are bumped only by their owner).
func (g *Gossip) merge(src, dst *view, now time.Time) {
	for m, hb := range src.hb {
		if hb > dst.hb[m] {
			dst.hb[m] = hb
			dst.heardAt[m] = now
		}
	}
}

// State returns what observer believes about member at now.
func (g *Gossip) State(observer, member string, now time.Time) MemberState {
	v := g.views[observer]
	if v == nil {
		return Dead
	}
	silent := now.Sub(v.heardAt[member])
	switch {
	case silent >= g.cfg.DeadAfter:
		return Dead
	case silent >= g.cfg.SuspectAfter:
		return Suspect
	}
	return Alive
}

// Verdict is the majority opinion about member among the other members
// that are up: Dead if more than half of them see it dead, Suspect if more
// than half see it at least suspect, else Alive. With no observer left the
// verdict is Alive, because nobody judges itself. In a group of two the one
// observer is the majority, although it cannot tell a crash of the other
// from its own bad link: run at least three nodes.
func (g *Gossip) Verdict(member string, now time.Time) MemberState {
	observers, dead, suspect := 0, 0, 0
	for _, o := range g.members {
		if o == member || !g.up[o] {
			continue
		}
		observers++
		switch g.State(o, member, now) {
		case Dead:
			dead++
			suspect++
		case Suspect:
			suspect++
		}
	}
	switch {
	case observers == 0:
		return Alive
	case 2*dead > observers:
		return Dead
	case 2*suspect > observers:
		return Suspect
	}
	return Alive
}

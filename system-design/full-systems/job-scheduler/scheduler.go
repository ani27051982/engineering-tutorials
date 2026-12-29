// A scheduler node. Every node runs the same loop every tick (1 s in the
// simulation, 25 ms in the HTTP server); steps 1 and 2 only when a third of
// the lease TTL has passed since the last time:
//
//  1. Heartbeat its membership row, renew the leases it holds and drop any
//     it lost.
//  2. Rebalance: rendezvous-hash the live nodes to find which partitions it
//     should own; release the others, try to acquire its own (a lease that
//     is still held by a dead node becomes free when it expires).
//  3. For each partition it safely owns, read the due jobs from the due
//     index, plan their runs (misfire policy, spread window, smearing) and
//     commit each plan with its fencing token.
//
// "Safely owns" means the node's own clock says the lease has more than
// SafetyMargin left, counted from the moment it sent the renewal (not from
// when the answer came back: a slow database must not stretch the lease).
// Fencing in the store is the backstop for everything the node cannot
// know about itself, such as a stop-the-world pause between the read and
// the commit.
//
// Author: Animesh Kumar Dubey

package scheduler

import (
	"errors"
	"log/slog"
	"sort"
	"strings"
	"sync"
	"time"
)

// NodeConfig configures a scheduler node.
type NodeConfig struct {
	ID               string
	Store            *Store
	Clock            Clock         // the node's own clock (nil: the store's clock)
	LeaseTTL         time.Duration // default 10 s
	SafetyMargin     time.Duration // stop firing this long before the lease ends, default TTL/5
	MembershipTTL    time.Duration // default LeaseTTL
	RenewEvery       time.Duration // heartbeat, renew and rebalance this often, default LeaseTTL/3
	MisfireThreshold time.Duration // a fire later than this is a misfire, default 60 s
	SmearWindow      time.Duration // spread catch-up runs over this window (0: no smearing)
	MaxFiresPerTick  int           // runs a node commits per tick, default 10,000
	MaxCatchUp       int           // fire times listed per job and tick, default 1,000 (the rest follow in the next ticks)
	UseLocalClock    bool          // bug: decide what is due by the node's own (possibly skewed) clock
	ReadReplica      bool          // read the due jobs from the lagging read replica
	Logger           *slog.Logger
}

type ownership struct {
	token       uint64
	localExpiry time.Time
}

// NodeStats counts what a node did.
type NodeStats struct {
	Ticks        int `json:"ticks"`
	Plans        int `json:"plans"`
	RunsCreated  int `json:"runs_created"`
	Duplicates   int `json:"duplicates"`
	Fenced       int `json:"fenced"`
	StaleJob     int `json:"stale_job"`
	Acquired     int `json:"leases_acquired"`
	Lost         int `json:"leases_lost"`
	Released     int `json:"leases_released"`
	Misfired     int `json:"misfired_times"`
	SkippedTimes int `json:"skipped_times"`
}

// Node is one scheduler process.
type Node struct {
	mu    sync.Mutex
	cfg   NodeConfig
	store *Store
	clock Clock
	log   *slog.Logger
	owned map[int]*ownership
	stats NodeStats
	down  bool

	liveKey   string   // membership the cached preferences were computed for
	pref      []string // preferred owner per partition
	lastRenew time.Time
}

// NewNode creates a scheduler node.
func NewNode(cfg NodeConfig) *Node {
	if cfg.LeaseTTL <= 0 {
		cfg.LeaseTTL = 10 * time.Second
	}
	if cfg.SafetyMargin <= 0 {
		cfg.SafetyMargin = cfg.LeaseTTL / 5
	}
	if cfg.MembershipTTL <= 0 {
		cfg.MembershipTTL = cfg.LeaseTTL
	}
	if cfg.RenewEvery <= 0 {
		cfg.RenewEvery = cfg.LeaseTTL / 3
	}
	if cfg.MisfireThreshold <= 0 {
		cfg.MisfireThreshold = time.Minute
	}
	if cfg.MaxFiresPerTick <= 0 {
		cfg.MaxFiresPerTick = 10000
	}
	if cfg.MaxCatchUp <= 0 {
		cfg.MaxCatchUp = 1000
	}
	if cfg.Logger == nil {
		cfg.Logger = QuietLogger()
	}
	clock := cfg.Clock
	if clock == nil {
		clock = cfg.Store.clock
	}
	return &Node{cfg: cfg, store: cfg.Store, clock: clock, log: cfg.Logger, owned: map[int]*ownership{}}
}

// ID returns the node id.
func (n *Node) ID() string { return n.cfg.ID }

// Stats returns a copy of the node's counters.
func (n *Node) Stats() NodeStats {
	n.mu.Lock()
	defer n.mu.Unlock()
	return n.stats
}

// Owned returns the partitions the node believes it owns, sorted.
func (n *Node) Owned() []int {
	n.mu.Lock()
	defer n.mu.Unlock()
	return n.ownedSorted()
}

func (n *Node) ownedSorted() []int {
	out := make([]int, 0, len(n.owned))
	for p := range n.owned {
		out = append(out, p)
	}
	sort.Ints(out)
	return out
}

// Crash stops the node: it forgets its leases (they expire in the store
// after LeaseTTL) and ticks do nothing until Restart.
func (n *Node) Crash() {
	n.mu.Lock()
	n.down = true
	n.owned = map[int]*ownership{}
	n.lastRenew = time.Time{}
	n.mu.Unlock()
}

// Restart brings a crashed node back with an empty memory.
func (n *Node) Restart() {
	n.mu.Lock()
	n.down = false
	n.mu.Unlock()
}

// Down reports whether the node is crashed.
func (n *Node) Down() bool {
	n.mu.Lock()
	defer n.mu.Unlock()
	return n.down
}

// Tick runs one round: leases, rebalance, then plan and commit due fires.
func (n *Node) Tick() {
	plans := n.Prepare()
	n.Commit(plans)
}

// Prepare does steps 1 to 3 up to the commit: it returns the plans it would
// commit. Tests and the simulation call Prepare and Commit separately to
// put a pause (a zombie) between them.
func (n *Node) Prepare() []FirePlan {
	n.mu.Lock()
	defer n.mu.Unlock()
	if n.down {
		return nil
	}
	n.stats.Ticks++
	if n.lastRenew.IsZero() || n.clock.Now().Sub(n.lastRenew) >= n.cfg.RenewEvery {
		if !n.maintain() {
			return nil // database down: do nothing; leases run out on their own
		}
	}
	return n.planDue()
}

// maintain is steps 1 and 2: membership heartbeat, lease renewals and the
// rebalance. It reports false if the database could not be reached.
func (n *Node) maintain() bool {
	if err := n.store.NodeHeartbeat(n.cfg.ID, n.cfg.MembershipTTL); err != nil {
		return false
	}
	n.lastRenew = n.clock.Now()
	for _, p := range n.ownedSorted() {
		own := n.owned[p]
		sent := n.clock.Now()
		ok, err := n.store.RenewLease(p, n.cfg.ID, own.token, n.cfg.LeaseTTL)
		if err != nil {
			continue
		}
		if !ok {
			delete(n.owned, p)
			n.stats.Lost++
			n.log.Warn("lease lost", "node", n.cfg.ID, "partition", p, "token", own.token)
			continue
		}
		own.localExpiry = sent.Add(n.cfg.LeaseTTL)
	}
	live, err := n.store.LiveNodes()
	if err != nil {
		return false
	}
	if key := strings.Join(live, ","); key != n.liveKey || n.pref == nil {
		n.liveKey, n.pref = key, make([]string, n.store.Partitions())
		for p := range n.pref {
			n.pref[p] = PreferredOwner(p, live)
		}
	}
	for p := 0; p < n.store.Partitions(); p++ {
		pref := n.pref[p]
		own, mine := n.owned[p]
		switch {
		case mine && pref != n.cfg.ID && pref != "":
			_ = n.store.ReleaseLease(p, n.cfg.ID, own.token)
			delete(n.owned, p)
			n.stats.Released++
		case !mine && pref == n.cfg.ID:
			sent := n.clock.Now()
			tok, ok, err := n.store.AcquireLease(p, n.cfg.ID, n.cfg.LeaseTTL)
			if err == nil && ok {
				n.owned[p] = &ownership{token: tok, localExpiry: sent.Add(n.cfg.LeaseTTL)}
				n.stats.Acquired++
				n.log.Info("lease acquired", "node", n.cfg.ID, "partition", p, "token", tok)
			}
		}
	}
	return true
}

// planDue is step 3 up to the commit.
func (n *Node) planDue() []FirePlan {
	decide := n.store.Now() // the database's clock: one clock for every node
	if n.cfg.UseLocalClock {
		decide = n.clock.Now()
	}
	budget := n.cfg.MaxFiresPerTick
	var plans []FirePlan
	for _, p := range n.ownedSorted() {
		own := n.owned[p]
		if !n.clock.Now().Before(own.localExpiry.Add(-n.cfg.SafetyMargin)) {
			continue // too close to the end of the lease to act safely
		}
		if budget <= 0 {
			break
		}
		var jobs []JobView
		var err error
		if n.cfg.ReadReplica {
			jobs, err = n.store.ReplicaDueJobs(p, decide, budget)
		} else {
			jobs, err = n.store.DueJobs(p, decide, budget)
		}
		if err != nil {
			return plans
		}
		for _, job := range jobs {
			if budget <= 0 {
				break // the job stays due: the next tick goes on
			}
			plan := n.plan(job, decide, p, own.token, budget)
			plans = append(plans, plan)
			budget -= max(1, len(plan.Runs))
		}
	}
	return plans
}

// plan decides the runs for one due job: list the fire times that are due,
// apply the misfire policy to those later than the threshold, and set each
// run's planned and due time (spread window, smearing of catch-up runs). It
// lists at most MaxCatchUp times, and no more than the tick's budget.
func (n *Node) plan(job JobView, decide time.Time, p int, token uint64, budget int) FirePlan {
	fp := FirePlan{Partition: p, Node: n.cfg.ID, Token: token, JobID: job.ID, Version: job.Version,
		Policy: job.Spec.Misfire}
	window := job.Spec.Window
	var times []time.Time
	missed := func(t time.Time) bool { return decide.Sub(PlannedAt(job.ID, t, window)) > n.cfg.MisfireThreshold }
	limit := min(n.cfg.MaxCatchUp, budget)
	t := job.NextFire
	for !t.IsZero() && !PlannedAt(job.ID, t, window).After(decide) && len(times) < limit {
		times = append(times, t)
		t = job.Next(t)
	}
	fp.Next = t
	var late []time.Time
	keep := map[time.Time]bool{}
	for _, ft := range times {
		if missed(ft) {
			late = append(late, ft)
		} else {
			keep[ft] = true
		}
	}
	fp.Misfired = len(late)
	switch job.Spec.Misfire {
	case MisfireFireAll:
		for _, ft := range late {
			keep[ft] = true
		}
	case MisfireSkip:
		fp.Skipped = len(late)
	default: // fire once now: the latest missed time stands for all of them
		if !t.IsZero() && missed(t) { // the list was cut: the latest one comes with a later tick
			fp.Skipped = len(late)
		} else if len(late) > 0 {
			keep[late[len(late)-1]] = true
			fp.Skipped = len(late) - 1
		}
	}
	lateSet := map[time.Time]bool{}
	for _, ft := range late {
		lateSet[ft] = true
	}
	for _, ft := range times {
		if !keep[ft] {
			continue
		}
		planned := PlannedAt(job.ID, ft, window)
		due := planned
		if lateSet[ft] && n.cfg.SmearWindow > 0 && job.Spec.Priority != PriorityHigh {
			due = decide.Add(SpreadOffset(job.ID+"#smear", ft, n.cfg.SmearWindow))
		}
		fp.Runs = append(fp.Runs, PlannedRun{ScheduledAt: ft, PlannedAt: planned, DueAt: due, CatchUp: lateSet[ft]})
	}
	return fp
}

// Commit sends prepared plans to the store. A fenced commit means the node
// lost the partition: it stops acting for it at once.
func (n *Node) Commit(plans []FirePlan) {
	n.mu.Lock()
	defer n.mu.Unlock()
	for _, pl := range plans {
		if n.down {
			return
		}
		n.stats.Plans++
		res, err := n.store.CommitFire(pl)
		switch {
		case errors.Is(err, ErrFenced):
			n.stats.Fenced++
			if own, ok := n.owned[pl.Partition]; ok && own.token == pl.Token {
				delete(n.owned, pl.Partition)
				n.stats.Lost++
			}
			n.log.Warn("fire fenced", "node", n.cfg.ID, "partition", pl.Partition, "job_id", pl.JobID, "token", pl.Token)
		case errors.Is(err, ErrStaleJob):
			n.stats.StaleJob++
		case errors.Is(err, ErrUnavailable):
			return
		case err == nil:
			n.stats.RunsCreated += len(res.Created)
			n.stats.Duplicates += res.Duplicates
			n.stats.Misfired += pl.Misfired - res.Left
			n.stats.SkippedTimes += pl.Skipped
			for _, id := range res.Created {
				n.log.Info("fired", "node", n.cfg.ID, "job_id", pl.JobID, "run_id", id, "token", pl.Token)
			}
		}
	}
}

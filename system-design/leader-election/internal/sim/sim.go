// Package sim is the deterministic half of make load-test: a client
// workload driving the real Raft code of this lesson on its virtual clock.
//
// One tick is read as 1 ms here, so the Raft timing is the usual 150-300
// ms election timeout and a 50 ms heartbeat, with 1-3 ms one-way network
// delay. Writes arrive as a Poisson process; each is proposed to the
// leader a client library knows about, retried with jittered exponential
// backoff (and the same Client and Seq, so a retry is idempotent) when the
// leader is unknown, refuses, loses the entry or does not answer within
// 100 ms, and abandoned after 2 s. Nothing sleeps and nothing touches the
// network, so every run gives the same numbers, which the regression
// golden file load_test_simulation.json checks.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"fmt"
	"math"
	"math/rand/v2"
	"strings"

	election "tutorials/system-design/leader-election"
)

// Config is one simulated run.
type Config struct {
	Name         string  `json:"name"`
	Nodes        int     `json:"nodes"`
	Rate         float64 `json:"writes_per_second"`
	Seconds      int     `json:"seconds"`
	DropPermille int     `json:"drop_permille"`
	// CrashLeaderAt crashes the leader this many seconds in (0: never);
	// it restarts RestartAfter seconds later.
	CrashLeaderAt float64 `json:"crash_leader_at_s,omitempty"`
	RestartAfter  float64 `json:"restart_after_s,omitempty"`
	Keys          int     `json:"keys"`
	Seed          uint64  `json:"seed"`
}

// Client behaviour, in ticks (ms).
const (
	AttemptTimeout = 100
	Deadline       = 2000
	BackoffBase    = 5
	BackoffCap     = 100
)

// RaftTiming is the Raft configuration of the simulation (1 tick = 1 ms).
func RaftTiming() election.RaftConfig {
	cfg := election.ReplicationConfig()
	cfg.ElectionTimeoutMin, cfg.ElectionTimeoutMax, cfg.HeartbeatInterval = 150, 300, 50
	cfg.SnapshotEvery = 10000
	return cfg
}

// Net is the simulated network: 1-3 ms one way.
func Net(drop int) election.NetConfig {
	return election.NetConfig{MinDelay: 1, MaxDelay: 3, DropPermille: drop}
}

// Result is what one run measured. Latency is from a write's arrival to
// the tick its commit was seen, retries included.
type Result struct {
	Name              string  `json:"name"`
	Nodes             int     `json:"nodes"`
	Offered           int     `json:"offered"`
	Committed         int     `json:"committed"`
	Failed            int     `json:"failed"`
	ErrorRatePct      float64 `json:"error_rate_pct"`
	CommitsPerSec     float64 `json:"commits_per_sec"`
	P50Ms             float64 `json:"p50_ms"`
	P95Ms             float64 `json:"p95_ms"`
	P99Ms             float64 `json:"p99_ms"`
	MaxMs             float64 `json:"max_ms"`
	Retries           int     `json:"retries"`
	DowntimeMs        int     `json:"write_downtime_ms"`
	LeaderChanges     int     `json:"leader_changes"`
	MessagesPerCommit float64 `json:"messages_per_commit"`
	Dropped           int     `json:"messages_dropped"`
	SnapshotsSent     int     `json:"snapshots_sent"`
	SafetyViolations  int     `json:"safety_violations"`
	// AckedLost counts acknowledged writes that some node has not applied at
	// the end, AppliedTwice the writes that more than one attempt applied.
	AckedLost         int  `json:"acknowledged_writes_lost"`
	AppliedTwice      int  `json:"writes_applied_twice"`
	StateMachinesSame bool `json:"state_machines_identical"`
}

type op struct {
	id        int
	arrive    float64 // ms since start
	attempts  []*election.Proposal
	attemptAt int // tick of the latest attempt
	nextTry   int // tick of the next attempt (0: waiting on one)
	tries     int
}

// Run simulates one configuration.
func Run(cfg Config) Result {
	ids := make([]int, cfg.Nodes)
	for i := range ids {
		ids[i] = i + 1
	}
	c, err := election.NewCluster(ids, RaftTiming(), Net(cfg.DropPermille), cfg.Seed)
	if err != nil {
		panic(err)
	}
	c.SetTickDuration(1e6) // 1 ms, for /metrics
	// Warm up: elect a leader and commit its no-op before the clock starts.
	c.RunUntil(5000, func() bool {
		id, _, ok := c.Leader()
		return ok && c.Status(id).CommitIndex > 0
	})
	rng := rand.New(rand.NewPCG(cfg.Seed, 7))
	start := c.Now()
	leaderChangesBefore := countLeaders(c)
	hint, _, _ := c.Leader()

	var ops, all []*op
	var lat []float64
	res := Result{Name: cfg.Name, Nodes: cfg.Nodes}
	nextArrival := rng.ExpFloat64() / cfg.Rate * 1000
	crashAt, restartAt, crashed := -1, -1, 0
	if cfg.CrashLeaderAt > 0 {
		crashAt = start + int(cfg.CrashLeaderAt*1000)
		restartAt = crashAt + int(cfg.RestartAfter*1000)
	}
	firstCommitAfterCrash := -1
	end := start + cfg.Seconds*1000
	sessions := 0

	attempt := func(o *op, now int) {
		o.tries++
		if o.tries > 1 {
			res.Retries++
		}
		o.attemptAt, o.nextTry = now, 0
		if s := c.Status(hint); !s.Up || s.Role != "leader" {
			if l, _, ok := c.Leader(); ok {
				hint = l // a client library re-discovers the leader
			}
		}
		p, err := c.Propose(hint, election.Command{Kind: "put", Key: fmt.Sprint("k", o.id%cfg.Keys),
			Value: fmt.Sprint(o.id), Client: fmt.Sprint("op", o.id), Seq: 1})
		if err != nil {
			if l, ok := election.IsNotLeader(err); ok && l != 0 {
				hint = l
			}
			backoff(o, now, rng)
			return
		}
		o.attempts = append(o.attempts, p)
	}

	for now := start; now < end || len(ops) > 0; {
		c.Tick()
		now = c.Now()
		if now == crashAt {
			if l, _, ok := c.Leader(); ok {
				c.Crash(l)
				crashed = l
			}
		}
		if now == restartAt && crashed != 0 {
			c.Restart(crashed)
		}
		for now < end && float64(now-start) >= nextArrival {
			o := &op{id: sessions, arrive: nextArrival}
			ops, all = append(ops, o), append(all, o)
			sessions++
			nextArrival += rng.ExpFloat64() / cfg.Rate * 1000
		}
		keep := ops[:0]
		for _, o := range ops {
			switch {
			case committed(o):
				lat = append(lat, float64(now-start)-o.arrive)
				res.Committed++
				if crashAt > 0 && now > crashAt && firstCommitAfterCrash < 0 {
					firstCommitAfterCrash = now
				}
			case float64(now-start)-o.arrive >= Deadline:
				res.Failed++
			case o.tries == 0 || (o.nextTry != 0 && now >= o.nextTry):
				attempt(o, now)
				keep = append(keep, o)
			case o.nextTry == 0 && (lost(o) || now-o.attemptAt >= AttemptTimeout):
				backoff(o, now, rng)
				keep = append(keep, o)
			default:
				keep = append(keep, o)
			}
		}
		ops = keep
		if now > end+5*Deadline {
			break
		}
	}
	res.Offered = sessions
	res.ErrorRatePct = round(100*float64(res.Failed)/float64(max(res.Offered, 1)), 3)
	res.CommitsPerSec = round(float64(res.Committed)/float64(cfg.Seconds), 1)
	res.P50Ms = percentile(lat, 50)
	res.P95Ms = percentile(lat, 95)
	res.P99Ms = percentile(lat, 99)
	res.MaxMs = percentile(lat, 100)
	if firstCommitAfterCrash > 0 {
		res.DowntimeMs = firstCommitAfterCrash - crashAt
	}
	res.LeaderChanges = countLeaders(c) - leaderChangesBefore
	st := c.NetStats()
	res.MessagesPerCommit = round(float64(st.Sent)/float64(max(res.Committed, 1)), 2)
	res.Dropped = st.Dropped
	for _, e := range c.Events() {
		if e.Kind == "safety-violation" {
			res.SafetyViolations++
		}
	}
	for _, id := range ids {
		res.SnapshotsSent += c.Counters(id).SnapshotsSent
	}
	res.StateMachinesSame = converged(c, ids)
	for _, o := range all {
		res.AckedLost += lostAfterAck(c, ids, o)
		if appliedBy(o) > 1 {
			res.AppliedTwice++
		}
	}
	return res
}

// lostAfterAck returns 1 if o was acknowledged but some node has not applied
// it. Every op is a client of its own, so its session shows whether it was.
func lostAfterAck(c *election.Cluster, ids []int, o *op) int {
	if !committed(o) {
		return 0
	}
	for _, id := range ids {
		if c.AppliedSeq(id, fmt.Sprint("op", o.id)) != 1 {
			return 1
		}
	}
	return 0
}

// appliedBy counts the attempts of o that changed the state machine: those
// that committed and were not recognised as a repeat.
func appliedBy(o *op) int {
	n := 0
	for _, p := range o.attempts {
		if done, err := p.Result(); done && err == nil && !p.Duplicate() {
			n++
		}
	}
	return n
}

func backoff(o *op, now int, rng *rand.Rand) {
	d := math.Min(BackoffCap, BackoffBase*math.Pow(2, float64(o.tries-1)))
	o.nextTry = now + 1 + int(d*(0.5+rng.Float64()/2)) // "equal jitter"
}

func committed(o *op) bool {
	for _, p := range o.attempts {
		if done, err := p.Result(); done && err == nil {
			return true
		}
	}
	return false
}

// lost reports whether the latest attempt failed for good (overwritten).
func lost(o *op) bool {
	if len(o.attempts) == 0 {
		return true
	}
	done, err := o.attempts[len(o.attempts)-1].Result()
	return done && err != nil
}

func countLeaders(c *election.Cluster) int {
	n := 0
	for _, e := range c.Events() {
		if e.Kind == "leader" {
			n++
		}
	}
	return n
}

// converged lets the cluster settle and reports whether every node holds
// the same state machine.
func converged(c *election.Cluster, ids []int) bool {
	c.SetDropPermille(0)
	c.Heal()
	for _, id := range ids {
		c.Restart(id)
	}
	c.RunUntil(5000, func() bool {
		l, _, ok := c.Leader()
		if !ok {
			return false
		}
		want := c.Status(l).CommitIndex
		for _, id := range ids {
			if c.Status(id).LastApplied != want {
				return false
			}
		}
		return true
	})
	first := c.StateMachine(ids[0])
	for _, id := range ids[1:] {
		other := c.StateMachine(id)
		if len(other) != len(first) {
			return false
		}
		for k, v := range first {
			if other[k] != v {
				return false
			}
		}
	}
	return true
}

func percentile(xs []float64, p float64) float64 {
	if len(xs) == 0 {
		return 0
	}
	s := append([]float64(nil), xs...)
	election.Percentile(s, 50) // sorts in place
	rank := int(math.Ceil(p / 100 * float64(len(s))))
	rank = min(max(rank, 1), len(s))
	return round(s[rank-1], 2)
}

func round(v float64, digits int) float64 {
	k := math.Pow(10, float64(digits))
	return math.Round(v*k) / k
}

// Configs are the six runs of make load-test: 3, 5 and 7 nodes on a
// healthy network, then each with 5% message loss and the leader crashed
// 10 s in (restarted 10 s later).
func Configs() []Config {
	var out []Config
	for _, chaos := range []bool{false, true} {
		for _, n := range []int{3, 5, 7} {
			cfg := Config{Name: fmt.Sprintf("%d nodes", n), Nodes: n, Rate: 1000, Seconds: 30, Keys: 1000, Seed: 1}
			if chaos {
				cfg.Name += ", 5% loss, leader crash"
				cfg.DropPermille = 50
				cfg.CrashLeaderAt, cfg.RestartAfter = 10, 10
			}
			out = append(out, cfg)
		}
	}
	return out
}

// RunAll runs every configuration.
func RunAll(cfgs []Config) []Result {
	out := make([]Result, 0, len(cfgs))
	for _, cfg := range cfgs {
		out = append(out, Run(cfg))
	}
	return out
}

// Table formats results as a fixed-width table.
func Table(rs []Result) string {
	var b strings.Builder
	fmt.Fprintf(&b, "%-32s %8s %9s %7s %9s %8s %8s %8s %9s %8s %9s\n", "configuration", "offered", "committed", "errors",
		"commits/s", "p50 ms", "p95 ms", "p99 ms", "downtime", "leaders", "msgs/cmt")
	for _, r := range rs {
		fmt.Fprintf(&b, "%-32s %8d %9d %6.2f%% %9.1f %8.2f %8.2f %8.2f %7d ms %8d %9.2f\n", r.Name, r.Offered, r.Committed,
			r.ErrorRatePct, r.CommitsPerSec, r.P50Ms, r.P95Ms, r.P99Ms, r.DowntimeMs, r.LeaderChanges, r.MessagesPerCommit)
	}
	return b.String()
}

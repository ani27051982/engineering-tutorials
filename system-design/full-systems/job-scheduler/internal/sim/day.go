// The one-day load test: 100,000 job definitions for 100 tenants, about
// 400,000 runs in one simulated day, with the midnight spike, a tenant that
// dumps 25,000 one-off jobs at 13:00, a scheduler node that pauses past its
// lease at 09:00 (the zombie), and the whole scheduler fleet down from 14:00
// to 15:00 (a bad deploy) followed by the catch-up. It runs the real store,
// scheduler nodes and queue on a virtual clock and checks every due fire
// time was executed exactly once.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"fmt"
	"sort"
	"time"

	js "tutorials/system-design/full-systems/job-scheduler"
)

// Job classes of the workload.
const (
	ClassMidnightStrict   = "midnight_strict"   // 00:00 sharp, high priority
	ClassMidnightFlexible = "midnight_flexible" // 00:00, but any time in the next 30 minutes is fine
	ClassDaily            = "daily"             // once a day at a random time
	ClassHourly           = "hourly"            // once an hour at a random minute
	ClassQuarter          = "quarter_hourly"    // every 15 minutes
	ClassWorkflow         = "workflow"          // a daily 4-step DAG
	ClassBulk             = "bulk_once"         // tenant-000's 25,000 one-off jobs, all at 13:00
	ClassOnce             = "once"              // one-off jobs spread over the day
)

// DayConfig is one configuration of the day simulation.
type DayConfig struct {
	Name         string `json:"name"`
	Jobs         int    `json:"jobs"`
	Nodes        int    `json:"scheduler_nodes"`
	Partitions   int    `json:"partitions"`
	Workers      int    `json:"workers"`
	Fairness     string `json:"fairness"`
	Spread       bool   `json:"spread_windows"`
	SmearMinutes int    `json:"smear_minutes"`
	Misfire      string `json:"misfire"`
	Fencing      bool   `json:"fencing"`
	Seed         uint64 `json:"-"`
}

// DayResult is what one configuration measured.
type DayResult struct {
	Config DayConfig `json:"config"`

	DueFireTimes     int `json:"due_fire_times"`
	ExecutedOnce     int `json:"executed_exactly_once"`
	ExecutedTwice    int `json:"effect_applied_twice"`
	DoubleFired      int `json:"fired_twice"`
	DeadLettered     int `json:"dead_lettered"`
	DroppedByMisfire int `json:"dropped_by_misfire_policy"`
	Missing          int `json:"missing"`

	RunsStarted int `json:"runs_started"`
	Attempts    int `json:"attempts"`
	Retries     int `json:"retries"`
	WorkerCrash int `json:"worker_crashes_after_effect"`
	EffectDedup int `json:"effects_deduplicated"`
	Fenced      int `json:"fenced_commits"`

	LatenessOnTime   Pcts `json:"lateness_on_time"`
	LatenessStrict   Pcts `json:"lateness_midnight_strict"`
	LatenessOthers13 Pcts `json:"lateness_other_tenants_13h"`
	LatenessBulk     Pcts `json:"lateness_bulk_tenant"`
	LatenessCatchUp  Pcts `json:"lateness_catch_up"`
	LatenessAfter15  Pcts `json:"lateness_on_time_15h"`

	PeakQueued       int     `json:"peak_queued"`
	PeakStartsPerMin int     `json:"peak_starts_per_minute"`
	WorkerUtilPct    float64 `json:"worker_utilisation_pct"`
	FailoverSeconds  float64 `json:"failover_seconds"`

	Midnight []MinutePoint `json:"midnight_minutes"`
	Bulk     []MinutePoint `json:"bulk_minutes"`
	Outage   []MinutePoint `json:"outage_minutes"`
}

// MinutePoint is one minute of a timeline.
type MinutePoint struct {
	Minute string `json:"minute"`
	Starts int    `json:"starts"`
	Queued int    `json:"queued"`
}

// DayStart is midnight of the simulated day.
var DayStart = js.Epoch

// JobPlan is one generated job and its class.
type JobPlan struct {
	Spec  js.JobSpec
	Class string
}

// Workload builds the deterministic job mix (n job definitions).
func Workload(n int, spread bool, misfire string) []JobPlan {
	share := []struct {
		class string
		pct   float64
	}{{ClassMidnightStrict, 4}, {ClassMidnightFlexible, 36}, {ClassDaily, 19}, {ClassWorkflow, 1},
		{ClassHourly, 8}, {ClassQuarter, 1}, {ClassBulk, 25}, {ClassOnce, 6}}
	var out []JobPlan
	for _, sh := range share {
		count := int(float64(n) * sh.pct / 100)
		for i := 0; i < count; i++ {
			out = append(out, makeJob(sh.class, i, spread, misfire))
		}
	}
	for len(out) < n {
		out = append(out, makeJob(ClassOnce, len(out), spread, misfire))
	}
	return out
}

func tenantFor(class string, i int) string {
	if class == ClassBulk {
		return "tenant-000"
	}
	// skewed: tenant k gets a share proportional to 1/k (a few big customers, a long tail)
	u := Unit(class, fmt.Sprint(i), "tenant")
	total := 0.0
	for k := 1; k < 100; k++ {
		total += 1 / float64(k)
	}
	acc := 0.0
	for k := 1; k < 100; k++ {
		acc += 1 / float64(k) / total
		if u < acc {
			return fmt.Sprintf("tenant-%03d", k)
		}
	}
	return "tenant-099"
}

func makeJob(class string, i int, spread bool, misfire string) JobPlan {
	key := fmt.Sprint(class, i)
	minute := int(Hash(key, "minute") % 60)
	hour := int(Hash(key, "hour") % 24)
	spec := js.JobSpec{Tenant: tenantFor(class, i), Name: key, Priority: js.PriorityNormal, MaxAttempts: 4,
		Timeout: 30 * time.Second, Concurrency: js.ConcurrencyAllow, Misfire: misfire}
	switch class {
	case ClassMidnightStrict:
		spec.Cron, spec.Priority = "0 0 * * *", js.PriorityHigh
	case ClassMidnightFlexible:
		spec.Cron = "0 0 * * *"
		if spread {
			spec.Window = 30 * time.Minute
		}
	case ClassDaily:
		spec.Cron = fmt.Sprintf("%d %d * * *", minute, hour)
	case ClassWorkflow:
		spec.Cron = fmt.Sprintf("%d %d * * *", minute, hour)
		spec.Workflow = []js.StepSpec{{Name: "extract"}, {Name: "transform_a", DependsOn: []string{"extract"}},
			{Name: "transform_b", DependsOn: []string{"extract"}}, {Name: "load", DependsOn: []string{"transform_a", "transform_b"}}}
	case ClassHourly:
		spec.Cron = fmt.Sprintf("%d * * * *", minute)
	case ClassQuarter:
		spec.Cron = fmt.Sprintf("%d/15 * * * *", minute%15)
	case ClassBulk:
		spec.RunAt = DayStart.Add(13 * time.Hour)
	case ClassOnce:
		spec.RunAt = DayStart.Add(time.Duration(Hash(key, "at")%86400) * time.Second)
	}
	if Hash(key, "poison")%2000 == 0 {
		spec.Work.AlwaysFail = true // 0.05% of jobs always fail: they end in the dead-letter queue
	}
	return JobPlan{Spec: spec, Class: class}
}

// RunDuration is the duration model: 60% of jobs take 0.2-1 s, 30% 1-4 s,
// 10% 4-15 s (mean about 2 s), with +-20% per attempt.
func RunDuration(l js.RunLease) time.Duration {
	u := Unit(l.JobID, "size")
	var base float64
	switch v := Unit(l.JobID, "len"); {
	case u < 0.6:
		base = 0.2 + 0.8*v
	case u < 0.9:
		base = 1 + 3*v
	default:
		base = 4 + 11*v
	}
	base *= 0.8 + 0.4*Unit(l.IdemKey, fmt.Sprint(l.Attempt), "jitter")
	return time.Duration(base * float64(time.Second)).Round(time.Millisecond)
}

// DayConfigs are the four configurations of make load-test.
func DayConfigs() []DayConfig {
	base := DayConfig{Jobs: 100000, Nodes: 4, Partitions: 64, Workers: 200, Fencing: true, Seed: 7}
	naive := base
	naive.Name, naive.Fairness, naive.Misfire = "naive: FIFO, no windows, fire all missed", js.FairFIFO, js.MisfireFireAll
	wfq := naive
	wfq.Name, wfq.Fairness = "WFQ per tenant", js.FairWFQ
	rec := wfq
	rec.Name, rec.Spread, rec.SmearMinutes, rec.Misfire = "recommended: WFQ, 30 min windows, smear 10 min, fire once", true, 10, js.MisfireFireOnce
	bug := rec
	bug.Name, bug.Fencing = "recommended without fencing and run key (zombie at 09:00)", false
	return []DayConfig{naive, wfq, rec, bug}
}

// RunDay simulates one day for a configuration.
func RunDay(cfg DayConfig) DayResult {
	start := DayStart.Add(-5 * time.Second)
	clock := js.NewManualClock(start)
	store := js.NewStore(js.StoreConfig{Clock: clock, Partitions: cfg.Partitions, Fairness: cfg.Fairness,
		Visibility: time.Minute, Seed: cfg.Seed, DropFinished: true,
		Backoff:      js.Backoff{Base: 10 * time.Second, Max: 10 * time.Minute, Factor: 2, Jitter: js.JitterFull},
		BugNoFencing: !cfg.Fencing, BugNoRunKey: !cfg.Fencing})
	plans := Workload(cfg.Jobs, cfg.Spread, cfg.Misfire)
	class := make(map[string]string, len(plans))
	ids := make([]string, len(plans))
	for i, p := range plans {
		v, _, err := store.CreateJob(p.Spec, "")
		if err != nil {
			panic(err)
		}
		class[v.ID] = p.Class
		ids[i] = v.ID
	}
	var nodes []*js.Node
	for i := 1; i <= cfg.Nodes; i++ {
		nodes = append(nodes, js.NewNode(js.NodeConfig{ID: fmt.Sprintf("sched-%d", i), Store: store,
			LeaseTTL: 10 * time.Second, MisfireThreshold: time.Minute,
			SmearWindow: time.Duration(cfg.SmearMinutes) * time.Minute, MaxFiresPerTick: 2000}))
	}
	e := &Engine{Clock: clock, Store: store, Nodes: nodes, Tick: time.Second, Workers: cfg.Workers,
		Duration: RunDuration,
		Fails:    func(l js.RunLease) bool { return Hash(l.IdemKey, fmt.Sprint(l.Attempt), "fail")%100 == 0 },
		Crashes:  func(l js.RunLease) bool { return Hash(l.IdemKey, fmt.Sprint(l.Attempt), "crash")%2000 == 0 }}
	var stale []js.FirePlan
	zombie := nodes[1]
	at := func(h, m, s int) time.Time { return DayStart.Add(time.Duration(h*3600+m*60+s) * time.Second) }
	var zombieParts []int
	failover := 0.0
	e.OnTick = func(now time.Time) {
		switch {
		case now.Equal(at(9, 0, 0)):
			zombieParts = zombie.Owned()
			stale = zombie.Prepare() // reads due jobs, then stops the world for 30 s before committing
			e.Paused[zombie.ID()] = true
		case now.Equal(at(9, 0, 30)):
			zombie.Commit(stale) // wakes up and commits what it read 30 s ago, with its old tokens
			e.Paused[zombie.ID()] = false
		case now.Equal(at(14, 0, 0)):
			for _, n := range nodes {
				n.Crash()
			}
		case now.Equal(at(15, 0, 0)):
			for _, n := range nodes {
				n.Restart()
			}
		}
		if failover == 0 && now.After(at(9, 0, 0)) && now.Before(at(9, 1, 0)) {
			leases := store.Leases()
			done := true
			for _, p := range zombieParts {
				done = done && leases[p].Owner != zombie.ID() && leases[p].Owner != "" && leases[p].Expires.After(now)
			}
			if done {
				failover = now.Sub(at(9, 0, 0)).Seconds()
			}
		}
	}
	schedUntil := DayStart.Add(24*time.Hour - time.Second)
	e.Run(schedUntil, schedUntil.Add(2*time.Hour))

	res := DayResult{Config: cfg, RunsStarted: len(e.Starts), Attempts: e.Attempts, WorkerCrash: e.WorkerCrash,
		PeakQueued: e.PeakQueued, FailoverSeconds: failover}
	m := store.Metrics()
	res.Retries = int(m.Retries.Total())
	res.EffectDedup = int(m.Effects.Value("deduplicated"))
	res.Fenced = int(m.FireRejected.Value("fenced"))
	for _, n := range nodes {
		res.DroppedByMisfire += n.Stats().SkippedTimes
	}
	// exactly-once audit: every fire time due during the day, from the schedules
	effects := store.EffectCounts()
	dead := map[string]bool{}
	for _, r := range store.DeadLetters() {
		dead[js.RunKey(r.JobID, r.ScheduledAt, r.Step)] = true
	}
	for i, p := range plans {
		for _, key := range expectedKeys(ids[i], p.Spec, schedUntil) {
			res.DueFireTimes++
			switch c := effects[key]; {
			case c == 1:
				res.ExecutedOnce++
			case c > 1:
				res.ExecutedTwice++
			case dead[key]:
				res.DeadLettered++
			}
		}
	}
	res.Missing = res.DueFireTimes - res.ExecutedOnce - res.ExecutedTwice - res.DeadLettered - res.DroppedByMisfire
	// lateness by group
	var onTime, strict, others, bulk, catchUp, after15 []time.Duration
	perMin := map[int64]int{}
	startsByKey := make(map[string]int, len(e.Starts))
	for _, s := range e.Starts {
		if startsByKey[s.Key]++; startsByKey[s.Key] == 2 {
			res.DoubleFired++
		}
		perMin[s.StartedAt.Unix()/60]++
		c := class[s.JobID]
		if s.CatchUp {
			catchUp = append(catchUp, s.Lateness)
			continue
		}
		onTime = append(onTime, s.Lateness)
		inBulk := !s.Planned.Before(at(13, 0, 0)) && s.Planned.Before(at(13, 10, 0))
		switch {
		case c == ClassMidnightStrict:
			strict = append(strict, s.Lateness)
		case c == ClassBulk:
			bulk = append(bulk, s.Lateness)
		case inBulk:
			others = append(others, s.Lateness)
		}
		if !s.Planned.Before(at(15, 0, 0)) && s.Planned.Before(at(15, 10, 0)) {
			after15 = append(after15, s.Lateness)
		}
	}
	res.LatenessOnTime, res.LatenessStrict, res.LatenessOthers13 = Percentiles(onTime), Percentiles(strict), Percentiles(others)
	res.LatenessBulk, res.LatenessCatchUp, res.LatenessAfter15 = Percentiles(bulk), Percentiles(catchUp), Percentiles(after15)
	for _, v := range perMin {
		res.PeakStartsPerMin = max(res.PeakStartsPerMin, v)
	}
	span := e.Clock.Now().Sub(DayStart)
	res.WorkerUtilPct = Round1(100 * e.BusyTime.Seconds() / (span.Seconds() * float64(cfg.Workers)))
	timeline := func(from time.Time, minutes int) []MinutePoint {
		var out []MinutePoint
		for i := 0; i < minutes; i++ {
			t := from.Add(time.Duration(i) * time.Minute)
			out = append(out, MinutePoint{Minute: t.Format("15:04"), Starts: perMin[t.Unix()/60], Queued: e.QueuedByMin[t.Unix()/60]})
		}
		return out
	}
	res.Midnight, res.Bulk, res.Outage = timeline(at(0, 0, 0), 40), timeline(at(12, 58, 0), 12), timeline(at(14, 58, 0), 20)
	return res
}

// expectedKeys lists the idempotency keys of every fire time of a job that
// is due on the simulated day (planned at or before until).
func expectedKeys(id string, spec js.JobSpec, until time.Time) []string {
	var times []time.Time
	if spec.Cron == "" {
		times = []time.Time{spec.RunAt}
	} else {
		sched := js.MustParseCron(spec.Cron)
		times = sched.Times(DayStart.Add(-time.Second), until, time.UTC, 200)
	}
	var keys []string
	for _, t := range times {
		if js.PlannedAt(id, t, spec.Window).After(until) {
			continue
		}
		if len(spec.Workflow) == 0 {
			keys = append(keys, js.RunKey(id, t, ""))
			continue
		}
		for _, st := range spec.Workflow {
			keys = append(keys, js.RunKey(id, t, st.Name))
		}
	}
	return keys
}

// RunAllDays runs every configuration.
func RunAllDays(cfgs []DayConfig) []DayResult {
	out := make([]DayResult, len(cfgs))
	for i, c := range cfgs {
		out[i] = RunDay(c)
	}
	return out
}

// DayTable formats the results as a text table.
func DayTable(rs []DayResult) string {
	t := &Table{Head: []string{"configuration", "due", "once", "fired twice", "effect twice", "dead", "dropped", "missing",
		"on-time p50", "p95", "p99", "strict 00:00 p99", "others 13h p99", "catch-up p99", "peak queue"}}
	for _, r := range rs {
		t.Add(r.Config.Name, r.DueFireTimes, r.ExecutedOnce, r.DoubleFired, r.ExecutedTwice, r.DeadLettered, r.DroppedByMisfire, r.Missing,
			secs(r.LatenessOnTime.P50), secs(r.LatenessOnTime.P95), secs(r.LatenessOnTime.P99), secs(r.LatenessStrict.P99),
			secs(r.LatenessOthers13.P99), secs(r.LatenessCatchUp.P99), r.PeakQueued)
	}
	return t.String()
}

func secs(v float64) string { return fmt.Sprintf("%.1f s", v) }

// SortedKeys returns a map's keys in order.
func SortedKeys[V any](m map[string]V) []string {
	out := make([]string, 0, len(m))
	for k := range m {
		out = append(out, k)
	}
	sort.Strings(out)
	return out
}

// Package scenarios holds the deterministic scripts behind the worked
// examples and the regression golden files. cmd/golden writes their output
// to tests/regression/golden, cmd/demo prints it, and the regression tests
// run them again and compare, so the three can never drift apart.
//
// Every scenario runs the real code of the lesson on a virtual clock.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"fmt"
	"math/rand/v2"
	"sort"
	"time"

	js "tutorials/system-design/full-systems/job-scheduler"
	"tutorials/system-design/full-systems/job-scheduler/internal/sim"
)

// Golden maps a golden-file name (without .json) to the value stored in it.
type Golden map[string]any

// Examples are the worked examples, in README order.
var Examples = []string{"cron_and_dst", "fencing_double_fire", "retries_and_exactly_once", "misfire_and_catch_up",
	"fairness_and_midnight", "workflow_dag"}

// All runs every scenario, the simulations included.
func All() Golden {
	g := Golden{}
	for k, v := range Quick() {
		g[k] = v
	}
	g["day_simulation"] = DaySimulation()
	return g
}

// Quick runs everything except the one-day simulation.
func Quick() Golden {
	return Golden{
		"cron_and_dst":                 CronAndDST(),
		"fencing_double_fire":          FencingDoubleFire(),
		"retries_and_exactly_once":     RetriesAndExactlyOnce(),
		"misfire_and_catch_up":         MisfireAndCatchUp(),
		"fairness_and_midnight":        FairnessAndMidnight(),
		"workflow_dag":                 WorkflowDAG(),
		"partitioning_and_consistency": PartitioningAndConsistency(),
		"due_index":                    sim.DueIndexComparison(sim.DefaultIndexConfig()),
	}
}

// DaySimulation is the load test's deterministic half.
func DaySimulation() any {
	cfgs := sim.DayConfigs()
	return map[string]any{
		"workload": "100,000 job definitions for 100 tenants (4% at 00:00 sharp, 36% at 00:00 with a 30 minute window " +
			"when windows are on, 19% daily, 1% daily 4-step workflows, 8% hourly, 1% every 15 min, 6% one-off over the day, " +
			"25% one-off from tenant-000 all at 13:00); 4 scheduler nodes, 64 partitions, 200 workers, runs of 0.2 to 15 s " +
			"(mean about 2 s), 1% of attempts fail, 0.05% of attempts crash after the effect, 0.05% of jobs always fail",
		"incidents": "09:00 sched-2 pauses for 30 s after reading its due jobs (lease TTL 10 s); 14:00 to 15:00 every " +
			"scheduler node is down",
		"results": sim.RunAllDays(cfgs),
	}
}

var day = time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)

func at(h, m, s int) time.Time { return day.Add(time.Duration(h*3600+m*60+s) * time.Second) }

func clockStr(t time.Time) string { return t.UTC().Format("15:04:05") }

// ---------------------------------------------------------------------------
// 1. Cron expressions, time zones and daylight saving
// ---------------------------------------------------------------------------

// CronCase is one expression and its next fire times.
type CronCase struct {
	Expr  string   `json:"expr"`
	Zone  string   `json:"zone"`
	After string   `json:"after_utc"`
	Next  []string `json:"next"`
	Note  string   `json:"note"`
}

// DSTDay summarises one daylight-saving day.
type DSTDay struct {
	Zone         string `json:"zone"`
	Date         string `json:"date"`
	Change       string `json:"change"`
	HoursInDay   int    `json:"hours_in_day"`
	HourlyRuns   int    `json:"hourly_job_runs"`
	Job0230      string `json:"job_0230"`
	Job0130      string `json:"job_0130"`
	Every15Count int    `json:"every_15_min_runs"`
}

func fmtLocal(t time.Time, loc *time.Location) string {
	return t.In(loc).Format("2006-01-02 15:04 MST") + " (" + t.UTC().Format("15:04Z") + ")"
}

// CronAndDST is worked example 1.
func CronAndDST() any {
	cases := []struct{ expr, zone, after, note string }{
		{"*/15 9-17 * * MON-FRI", "UTC", "2026-01-02T16:50:00Z", "ranges, steps and weekday names; Friday 17:30 is the last of the week"},
		{"0 0 13 * FRI", "UTC", "2026-02-01T00:00:00Z", "both day fields set: the 13th OR a Friday (Vixie cron rule)"},
		{"0 0 29 2 *", "UTC", "2026-01-01T00:00:00Z", "a leap-day job waits two years"},
		{"0 9 * * *", "Asia/Kolkata", "2026-03-07T00:00:00Z", "a zone without daylight saving: always 03:30 UTC"},
		{"30 2 * * *", "America/New_York", "2026-03-06T12:00:00Z", "spring forward: 02:30 does not exist on 03-08, the run moves to 03:00, the end of the gap"},
		{"30 2 * * *", "America/New_York", "2026-10-31T00:00:00Z", "fall back: 02:30 happens once (after the clock went back), one run"},
		{"30 1 * * *", "America/New_York", "2026-10-31T00:00:00Z", "fall back: 01:30 happens twice, a fixed-time job runs at the first"},
		{"0 * * * *", "America/New_York", "2026-11-01T04:30:00Z", "fall back: an interval job runs at both 01:00s, every real hour"},
		{"30 1 * * *", "Europe/London", "2026-03-28T00:00:00Z", "London springs forward at 01:00: 01:30 runs at 02:00 BST"},
	}
	var out []CronCase
	for _, c := range cases {
		loc, _ := js.LoadZone(c.zone)
		s := js.MustParseCron(c.expr)
		after, _ := time.Parse(time.RFC3339, c.after)
		cc := CronCase{Expr: c.expr, Zone: c.zone, After: c.after, Note: c.note}
		t := after
		for i := 0; i < 3; i++ {
			t = s.Next(t, loc)
			cc.Next = append(cc.Next, fmtLocal(t, loc))
		}
		out = append(out, cc)
	}
	var days []DSTDay
	for _, d := range []struct {
		zone   string
		y, m   int
		d      int
		change string
	}{
		{"America/New_York", 2026, 3, 8, "spring forward 02:00 -> 03:00"},
		{"America/New_York", 2026, 11, 1, "fall back 02:00 -> 01:00"},
		{"Europe/London", 2026, 3, 29, "spring forward 01:00 -> 02:00"},
		{"Europe/London", 2026, 10, 25, "fall back 02:00 -> 01:00"},
	} {
		loc, _ := js.LoadZone(d.zone)
		start := time.Date(d.y, time.Month(d.m), d.d, 0, 0, 0, 0, loc)
		end := start.AddDate(0, 0, 1)
		from, until := start.Add(-time.Second), end.Add(-time.Second)
		one := func(expr string) string {
			var parts []string
			for _, t := range js.MustParseCron(expr).Times(from, until, loc, 10) {
				parts = append(parts, t.In(loc).Format("15:04 MST"))
			}
			if len(parts) == 0 {
				return "no run"
			}
			s := parts[0]
			for _, p := range parts[1:] {
				s += ", " + p
			}
			return s
		}
		days = append(days, DSTDay{Zone: d.zone, Date: start.Format("2006-01-02"), Change: d.change,
			HoursInDay: int(end.Sub(start).Hours()), HourlyRuns: len(js.MustParseCron("0 * * * *").Times(from, until, loc, 100)),
			Job0230: one("30 2 * * *"), Job0130: one("30 1 * * *"),
			Every15Count: len(js.MustParseCron("*/15 * * * *").Times(from, until, loc, 200))})
	}
	var errs []string
	for _, bad := range []string{"60 * * * *", "* * * * 8", "*/0 * * * *", "0 0 30 2 *"} {
		spec := js.JobSpec{Cron: bad}
		spec.Defaults()
		_, _, err := spec.Validate()
		errs = append(errs, err.Error())
	}
	return map[string]any{"expressions": out, "dst_days": days, "rejected": errs}
}

// ---------------------------------------------------------------------------
// 2. Fencing: the double fire from an expired lease
// ---------------------------------------------------------------------------

// FencingVariant is one configuration of the zombie scenario.
type FencingVariant struct {
	Variant       string   `json:"variant"`
	Zombie        string   `json:"zombie"`
	Partition     int      `json:"partition"`
	RunsFor1000   int      `json:"runs_for_10_00"`
	EffectsFor100 int      `json:"effects_for_10_00"`
	ZombieCommit  string   `json:"zombie_commit"`
	Timeline      []string `json:"timeline,omitempty"`
}

func fencingRun(name string, noFence, noKey, noExec, timeline bool) FencingVariant {
	clock := js.NewManualClock(at(9, 59, 50))
	store := js.NewStore(js.StoreConfig{Clock: clock, Partitions: 8, BugNoFencing: noFence, BugNoRunKey: noKey,
		BugNoExecutionRecord: noExec})
	job, _, _ := store.CreateJob(js.JobSpec{Tenant: "acme", Name: "invoice-sweep", Cron: "* * * * *",
		Work: js.WorkSpec{Duration: 2 * time.Second}}, "")
	ids := []string{"sched-1", "sched-2"}
	var nodes []*js.Node
	for _, id := range ids {
		nodes = append(nodes, js.NewNode(js.NodeConfig{ID: id, Store: store, LeaseTTL: 10 * time.Second}))
	}
	p := job.Partition
	zombieID := js.PreferredOwner(p, ids)
	var zombie *js.Node
	for _, n := range nodes {
		if n.ID() == zombieID {
			zombie = n
		}
	}
	v := FencingVariant{Variant: name, Zombie: zombieID, Partition: p}
	key := js.RunKey(job.ID, at(10, 0, 0), "")
	var events []string
	var stale []js.FirePlan
	lastOwner, lastToken := "", uint64(0)
	seenRuns := map[string]bool{}
	expiryNoted := false
	prev := clock.Now()
	note := func(t time.Time, s string) {
		if timeline {
			events = append(events, clockStr(t)+" "+s)
		}
	}
	observe := func(now time.Time) {
		l := store.Leases()[p]
		if l.Owner != lastOwner || l.Token != lastToken {
			if l.Owner != "" {
				note(prev, fmt.Sprintf("%s holds partition %d with token %d", l.Owner, p, l.Token))
			}
			lastOwner, lastToken, expiryNoted = l.Owner, l.Token, false
		}
		if !expiryNoted && l.Owner == zombieID && !now.Before(l.Expires) {
			note(l.Expires, fmt.Sprintf("the lease of %s (token %d) expires; %s is still paused", zombieID, l.Token, zombieID))
			expiryNoted = true
		}
		runs, _ := store.JobRuns(job.ID, 50)
		sort.Slice(runs, func(i, j int) bool { return runs[i].ID < runs[j].ID })
		for _, r := range runs {
			if !seenRuns[r.ID] && r.ScheduledAt.Equal(at(10, 0, 0)) {
				seenRuns[r.ID] = true
				note(prev, fmt.Sprintf("%s fires 10:00:00 as %s with token %d", r.FiredBy, r.ID, r.FenceToken))
			}
		}
		prev = now
	}
	eng := &sim.Engine{Clock: clock, Store: store, Nodes: nodes, Workers: 2,
		Duration: func(js.RunLease) time.Duration { return 2 * time.Second }}
	eng.OnTick = func(now time.Time) {
		observe(now)
		switch {
		case now.Equal(at(10, 0, 0)):
			stale = zombie.Prepare()
			eng.Paused[zombieID] = true
			note(now, fmt.Sprintf("%s reads job %s due at 10:00:00 (token %d), then a 30 s stop-the-world pause starts",
				zombieID, job.ID, store.Leases()[p].Token))
		case now.Equal(at(10, 0, 30)):
			before := store.Metrics().FireRejected.Value("fenced")
			dupBefore := store.Metrics().Fires.Value("duplicate")
			zombie.Commit(stale)
			eng.Paused[zombieID] = false
			switch {
			case store.Metrics().FireRejected.Value("fenced") > before:
				v.ZombieCommit = "rejected: fenced (stale token)"
			case store.Metrics().Fires.Value("duplicate") > dupBefore:
				v.ZombieCommit = "duplicate suppressed by the unique run key"
			default:
				v.ZombieCommit = "accepted: a second run for 10:00:00"
			}
			note(now, fmt.Sprintf("%s wakes up and commits its plan with its old token: %s", zombieID, v.ZombieCommit))
		}
	}
	eng.Run(at(10, 1, 5), at(10, 3, 0))
	if timeline {
		v.Timeline = events
	}
	for _, r := range eng.Starts {
		if r.Key == key {
			v.RunsFor1000++
		}
	}
	v.EffectsFor100 = store.EffectCounts()[key]
	return v
}

// FencingDoubleFire is worked example 2.
func FencingDoubleFire() any {
	return map[string]any{
		"setup": "2 scheduler nodes, 8 partitions, lease TTL 10 s renewed every 3.3 s; one job fires every minute; " +
			"the node owning its partition reads the 10:00:00 fire and then pauses for 30 s (a GC pause, a frozen VM)",
		"variants": []FencingVariant{
			fencingRun("bug: no fencing, no unique run key, no execution record", true, true, true, true),
			fencingRun("no fencing, no unique run key (execution record only)", true, true, false, false),
			fencingRun("unique run key only (no fencing)", true, false, false, false),
			fencingRun("fix: fencing token (all three rules on)", false, false, false, true),
		},
	}
}

// ---------------------------------------------------------------------------
// 3. Retries, dead letters, crashes and exactly-once effects
// ---------------------------------------------------------------------------

// Attempt is one attempt of a run.
type Attempt struct {
	Attempt int    `json:"attempt"`
	Start   string `json:"start"`
	End     string `json:"end"`
	Outcome string `json:"outcome"`
}

// JobTrace is the attempts of one job's run.
type JobTrace struct {
	Job      string    `json:"job"`
	Setup    string    `json:"setup"`
	Attempts []Attempt `json:"attempts"`
	Final    string    `json:"final_state"`
	Effects  int       `json:"effects_applied"`
	Reason   string    `json:"reason,omitempty"`
}

func retryRun(noExec bool) ([]JobTrace, []string) {
	clock := js.NewManualClock(at(9, 59, 58))
	store := js.NewStore(js.StoreConfig{Clock: clock, Partitions: 4, Visibility: 30 * time.Second, Seed: 42,
		Backoff: js.Backoff{Base: 10 * time.Second, Max: 5 * time.Minute, Factor: 2, Jitter: js.JitterFull}, BugNoExecutionRecord: noExec})
	type def struct {
		name, setup string
		spec        js.JobSpec
	}
	ten := at(10, 0, 0)
	defs := []def{
		{"flaky", "fails its first 2 attempts, max 4 attempts", js.JobSpec{MaxAttempts: 4, Work: js.WorkSpec{Duration: time.Second, FailAttempts: 2}}},
		{"poison", "fails every attempt, max 3 attempts", js.JobSpec{MaxAttempts: 3, Work: js.WorkSpec{Duration: time.Second, AlwaysFail: true}}},
		{"crash-before-ack", "worker applies the effect, then dies before acking (visibility timeout 30 s)", js.JobSpec{MaxAttempts: 3, Work: js.WorkSpec{Duration: 2 * time.Second, CrashAttempts: 1}}},
		{"too-slow", "takes 45 s, timeout 20 s, max 2 attempts", js.JobSpec{MaxAttempts: 2, Timeout: 20 * time.Second, Work: js.WorkSpec{Duration: 45 * time.Second}}},
		{"cancelled", "takes 120 s, cancelled through the API at 10:00:20", js.JobSpec{MaxAttempts: 3, Timeout: 5 * time.Minute, Work: js.WorkSpec{Duration: 120 * time.Second}}},
	}
	names := map[string]string{}
	keys := map[string]string{}
	for _, d := range defs {
		d.spec.Tenant, d.spec.Name, d.spec.RunAt = "acme", d.name, ten
		v, _, _ := store.CreateJob(d.spec, "")
		names[v.ID] = d.name
		keys[d.name] = js.RunKey(v.ID, ten, "")
	}
	node := js.NewNode(js.NodeConfig{ID: "sched-1", Store: store})
	traces := map[string]*JobTrace{}
	for _, d := range defs {
		traces[d.name] = &JobTrace{Job: d.name, Setup: d.setup}
	}
	var log []string
	eng := &sim.Engine{Clock: clock, Store: store, Nodes: []*js.Node{node}, Workers: 5, Heartbeats: true,
		Duration: func(l js.RunLease) time.Duration { return l.Work.Duration }}
	eng.Trace = func(ev string, l js.RunLease, now time.Time) {
		tr := traces[names[l.JobID]]
		if ev == "start" {
			tr.Attempts = append(tr.Attempts, Attempt{Attempt: l.Attempt, Start: clockStr(now)})
			return
		}
		a := &tr.Attempts[len(tr.Attempts)-1]
		a.End, a.Outcome = clockStr(now), ev
		if ev == "crash" {
			a.Outcome = "ok, then the worker crashed before acking"
		}
	}
	var cancelID string
	eng.OnTick = func(now time.Time) {
		if now.Equal(at(10, 0, 20)) {
			for id, n := range names {
				if n == "cancelled" {
					runs, _ := store.JobRuns(id, 1)
					cancelID = runs[0].ID
					r, err := store.CancelRun(cancelID)
					log = append(log, fmt.Sprintf("10:00:20 cancel %s (state %s): %v", cancelID, r.State, errOrOK(err)))
				}
			}
		}
	}
	eng.Run(at(10, 0, 1), at(10, 30, 0))
	effects := store.EffectCounts()
	var out []JobTrace
	for _, d := range defs {
		tr := traces[d.name]
		for id, n := range names {
			if n == d.name {
				runs, _ := store.JobRuns(id, 1)
				tr.Final, tr.Reason = runs[0].State, runs[0].Reason
			}
		}
		if tr.Final == js.RunSucceeded {
			tr.Reason = ""
		}
		tr.Effects = effects[keys[d.name]]
		out = append(out, *tr)
	}
	m := store.Metrics()
	log = append(log, fmt.Sprintf("dead-letter queue: %d run(s); effects deduplicated by the execution record: %g; retries: %g",
		len(store.DeadLetters()), m.Effects.Value("deduplicated"), m.Retries.Total()))
	return out, log
}

func errOrOK(err error) string {
	if err == nil {
		return "ok"
	}
	return err.Error()
}

// RetriesAndExactlyOnce is worked example 3.
func RetriesAndExactlyOnce() any {
	traces, log := retryRun(false)
	bug, _ := retryRun(true)
	var bugCrash JobTrace
	for _, t := range bug {
		if t.Job == "crash-before-ack" {
			bugCrash = t
		}
	}
	b := js.Backoff{Base: 10 * time.Second, Max: 5 * time.Minute, Factor: 2}
	var table []map[string]any
	rnd := rand.New(rand.NewPCG(1, 2))
	for n := 1; n <= 7; n++ {
		full := js.Backoff{Base: b.Base, Max: b.Max, Factor: 2, Jitter: js.JitterFull}
		eq := js.Backoff{Base: b.Base, Max: b.Max, Factor: 2, Jitter: js.JitterEqual}
		table = append(table, map[string]any{"retry": n, "ceiling_s": b.Ceiling(n).Seconds(),
			"full_jitter_sample_s":  sim.Round1(full.Delay(n, rnd).Seconds()),
			"equal_jitter_sample_s": sim.Round1(eq.Delay(n, rnd).Seconds())})
	}
	// 1,000 runs fail at the same instant (a dependency blip): when do their retries land?
	herd := map[string]any{}
	for _, mode := range []string{js.JitterNone, js.JitterEqual, js.JitterFull} {
		bo := js.Backoff{Base: 10 * time.Second, Max: 5 * time.Minute, Factor: 2, Jitter: mode}
		r := rand.New(rand.NewPCG(7, 7))
		peak := map[int]int{}
		var peaks []int
		for retry := 1; retry <= 3; retry++ {
			per := map[int64]int{}
			for i := 0; i < 1000; i++ {
				per[int64(bo.Delay(retry, r)/time.Second)]++
			}
			best := 0
			for _, c := range per {
				best = max(best, c)
			}
			peak[retry] = best
			peaks = append(peaks, best)
		}
		herd[mode] = map[string]any{"peak_retries_in_one_second": peaks, "spread_s": []float64{
			bo.Ceiling(1).Seconds(), bo.Ceiling(2).Seconds(), bo.Ceiling(3).Seconds()}}
	}
	return map[string]any{
		"setup": "one-off jobs due at 10:00:00, 5 workers, backoff 10 s doubling to 5 min with full jitter (seed 42), " +
			"visibility timeout 30 s",
		"jobs":                         traces,
		"log":                          log,
		"bug_without_execution_record": bugCrash,
		"backoff_table":                table,
		"retry_herd_1000_failures":     herd,
	}
}

// ---------------------------------------------------------------------------
// 4. Misfires and the catch-up storm
// ---------------------------------------------------------------------------

// PolicyResult is what one misfire policy did after an outage.
type PolicyResult struct {
	Policy    string   `json:"policy"`
	Runs      []string `json:"runs_after_recovery"`
	Skipped   int      `json:"missed_times_dropped"`
	NextFire  string   `json:"next_fire"`
	OnTimeRun string   `json:"late_but_not_misfired"`
}

func misfirePolicy(policy, concurrency string, takes time.Duration) PolicyResult {
	clock := js.NewManualClock(at(10, 0, 0))
	store := js.NewStore(js.StoreConfig{Clock: clock, Partitions: 1})
	job, _, _ := store.CreateJob(js.JobSpec{Tenant: "acme", Name: "sync", Cron: "*/15 * * * *", Misfire: policy,
		Concurrency: concurrency, Timeout: 10 * time.Minute, Work: js.WorkSpec{Duration: takes}}, "")
	node := js.NewNode(js.NodeConfig{ID: "sched-1", Store: store, MisfireThreshold: time.Minute})
	eng := &sim.Engine{Clock: clock, Store: store, Nodes: []*js.Node{node}, Workers: 4, Heartbeats: true,
		Duration: func(l js.RunLease) time.Duration { return l.Work.Duration }}
	eng.OnTick = func(now time.Time) {
		switch {
		case now.Equal(at(10, 7, 0)):
			node.Crash()
		case now.Equal(at(11, 8, 0)):
			node.Restart()
		case now.Equal(at(11, 30, 0)):
			node.Crash() // down for 40 s: the 11:30 fire is 40 s late, under the 60 s threshold
		case now.Equal(at(11, 30, 40)):
			node.Restart()
		}
	}
	eng.Run(at(11, 35, 0), at(11, 40, 0))
	res := PolicyResult{Policy: policy, Skipped: node.Stats().SkippedTimes}
	runs, _ := store.JobRuns(job.ID, 50)
	sort.Slice(runs, func(i, j int) bool { return runs[i].ID < runs[j].ID })
	for _, r := range runs {
		switch {
		case r.CatchUp:
			res.Runs = append(res.Runs, fmt.Sprintf("%s (catch-up, started %s)", clockStr(r.ScheduledAt), clockStr(r.FirstStart)))
		case r.ScheduledAt.Equal(at(11, 30, 0)):
			res.OnTimeRun = fmt.Sprintf("11:30:00 started %s, %.0f s late, a normal run", clockStr(r.FirstStart), r.Lateness().Seconds())
		}
	}
	v, _ := store.GetJob(job.ID)
	res.NextFire = clockStr(v.NextFire)
	return res
}

// StormResult is one run of the catch-up storm.
type StormResult struct {
	Smear          string            `json:"smear"`
	CatchUpRuns    int               `json:"catch_up_runs"`
	PeakQueued     int               `json:"peak_queued"`
	PeakStartsMin  int               `json:"peak_starts_per_minute"`
	OnTimeLateness sim.Pcts          `json:"on_time_lateness_11_00_to_11_20"`
	CatchUpLate    sim.Pcts          `json:"catch_up_lateness"`
	Minutes        []sim.MinutePoint `json:"minutes"`
}

func storm(smear time.Duration) StormResult {
	clock := js.NewManualClock(at(9, 0, 0))
	store := js.NewStore(js.StoreConfig{Clock: clock, Partitions: 8, Visibility: time.Minute})
	for i := 0; i < 3000; i++ {
		spec := js.JobSpec{Tenant: fmt.Sprintf("tenant-%d", i%10), Name: fmt.Sprint("job", i), Misfire: js.MisfireFireOnce,
			Concurrency: js.ConcurrencyAllow}
		if i < 2000 {
			spec.Cron = fmt.Sprintf("%d * * * *", sim.Hash(fmt.Sprint(i), "m")%60)
		} else {
			spec.Cron = fmt.Sprintf("%d/5 * * * *", i%5)
		}
		if _, _, err := store.CreateJob(spec, ""); err != nil {
			panic(err)
		}
	}
	var nodes []*js.Node
	for i := 1; i <= 2; i++ {
		nodes = append(nodes, js.NewNode(js.NodeConfig{ID: fmt.Sprintf("sched-%d", i), Store: store, SmearWindow: smear}))
	}
	eng := &sim.Engine{Clock: clock, Store: store, Nodes: nodes, Workers: 20,
		Duration: func(l js.RunLease) time.Duration {
			return time.Duration(1000+sim.Hash(l.JobID, "d")%2000) * time.Millisecond
		}}
	eng.OnTick = func(now time.Time) {
		switch {
		case now.Equal(at(10, 0, 0)):
			for _, n := range nodes {
				n.Crash()
			}
		case now.Equal(at(11, 0, 0)):
			for _, n := range nodes {
				n.Restart()
			}
		}
	}
	eng.Run(at(12, 0, 0), at(12, 30, 0))
	res := StormResult{Smear: "none", PeakQueued: eng.PeakQueued}
	if smear > 0 {
		res.Smear = smear.String()
	}
	perMin := map[int64]int{}
	var onTime, catchUp []time.Duration
	for _, s := range eng.Starts {
		if s.StartedAt.After(at(10, 58, 0)) {
			perMin[s.StartedAt.Unix()/60]++
		}
		if s.CatchUp {
			catchUp = append(catchUp, s.Lateness)
		} else if !s.Planned.Before(at(11, 0, 0)) && s.Planned.Before(at(11, 20, 0)) {
			onTime = append(onTime, s.Lateness)
		}
	}
	res.CatchUpRuns = len(catchUp)
	for _, v := range perMin {
		res.PeakStartsMin = max(res.PeakStartsMin, v)
	}
	res.OnTimeLateness, res.CatchUpLate = sim.Percentiles(onTime), sim.Percentiles(catchUp)
	for i := 0; i < 22; i++ {
		t := at(10, 58, 0).Add(time.Duration(i) * time.Minute)
		res.Minutes = append(res.Minutes, sim.MinutePoint{Minute: t.Format("15:04"), Starts: perMin[t.Unix()/60],
			Queued: eng.QueuedByMin[t.Unix()/60]})
	}
	return res
}

// MisfireAndCatchUp is worked example 4.
func MisfireAndCatchUp() any {
	return map[string]any{
		"policies_setup": "a job every 15 minutes; the only scheduler node is down from 10:07 to 11:08 (it misses " +
			"10:15, 10:30, 10:45 and 11:00), then down again from 11:30:00 to 11:30:40; misfire threshold 60 s",
		"policies": []PolicyResult{misfirePolicy(js.MisfireFireOnce, js.ConcurrencyAllow, time.Second),
			misfirePolicy(js.MisfireFireAll, js.ConcurrencyAllow, time.Second), misfirePolicy(js.MisfireSkip, js.ConcurrencyAllow, time.Second)},
		"one_at_a_time_setup": "the same job with misfire fire_all, concurrency forbid and runs of 5 minutes: the missed " +
			"times wait in line behind each other, and so does 11:15, which is on time but finds the job behind",
		"one_at_a_time": misfirePolicy(js.MisfireFireAll, js.ConcurrencyForbid, 5*time.Minute),
		"storm_setup": "3,000 jobs (2,000 hourly, 1,000 every 5 minutes), 10 tenants, 2 scheduler nodes, 20 workers, " +
			"runs of 1 to 3 s (capacity about 600 runs a minute, normal load about 230); every scheduler down from " +
			"10:00 to 11:00; misfire policy fire_once_now",
		"storm": []StormResult{storm(0), storm(10 * time.Minute)},
	}
}

// ---------------------------------------------------------------------------
// 5. Fairness between tenants, the midnight herd, overlapping runs
// ---------------------------------------------------------------------------

// FairnessResult is one queueing mode with a bulk tenant.
type FairnessResult struct {
	Mode        string   `json:"mode"`
	Small       sim.Pcts `json:"small_tenants_lateness"`
	Bulk        sim.Pcts `json:"bulk_tenant_lateness"`
	BulkDoneAt  string   `json:"bulk_tenant_done_at"`
	SmallDoneAt string   `json:"small_tenants_done_at"`
}

func fairness(mode string, quota int) FairnessResult {
	clock := js.NewManualClock(at(11, 59, 58))
	store := js.NewStore(js.StoreConfig{Clock: clock, Partitions: 8, Fairness: mode, TenantMaxRunning: quota,
		Visibility: time.Minute})
	for i := 0; i < 2000; i++ {
		_, _, _ = store.CreateJob(js.JobSpec{Tenant: "bulk", Name: fmt.Sprint("b", i), RunAt: at(12, 0, 0)}, "")
	}
	for t := 0; t < 9; t++ {
		for k := 0; k < 5; k++ {
			_, _, _ = store.CreateJob(js.JobSpec{Tenant: fmt.Sprintf("small-%d", t), Name: fmt.Sprint("s", k),
				RunAt: at(12, 0, 30).Add(time.Duration(k*45+t*3) * time.Second)}, "")
		}
	}
	node := js.NewNode(js.NodeConfig{ID: "sched-1", Store: store})
	eng := &sim.Engine{Clock: clock, Store: store, Nodes: []*js.Node{node}, Workers: 10,
		Duration: func(js.RunLease) time.Duration { return time.Second }}
	var small, bulk []time.Duration
	var smallDone, bulkDone time.Time
	eng.OnStart = func(s sim.Start) {
		end := s.StartedAt.Add(time.Second)
		if s.Tenant == "bulk" {
			bulk = append(bulk, s.Lateness)
			if end.After(bulkDone) {
				bulkDone = end
			}
		} else {
			small = append(small, s.Lateness)
			if end.After(smallDone) {
				smallDone = end
			}
		}
	}
	eng.Run(at(12, 10, 0), at(12, 30, 0))
	name := mode
	if quota > 0 {
		name = fmt.Sprintf("%s + quota %d running per tenant", mode, quota)
	}
	return FairnessResult{Mode: name, Small: sim.Percentiles(small), Bulk: sim.Percentiles(bulk),
		BulkDoneAt: clockStr(bulkDone), SmallDoneAt: clockStr(smallDone)}
}

// MidnightResult is one run of the midnight herd.
type MidnightResult struct {
	Windows       string   `json:"flexible_jobs_window"`
	PeakStartsSec int      `json:"peak_starts_per_second"`
	PeakQueued    int      `json:"peak_queued"`
	Strict        sim.Pcts `json:"strict_lateness"`
	Flexible      sim.Pcts `json:"flexible_lateness_vs_planned"`
	FlexibleDelay sim.Pcts `json:"flexible_delay_vs_midnight"`
	LastStart     string   `json:"last_start"`
}

func midnight(window time.Duration) MidnightResult {
	clock := js.NewManualClock(at(0, 0, 0).Add(-3 * time.Second))
	store := js.NewStore(js.StoreConfig{Clock: clock, Partitions: 8, Visibility: time.Minute})
	strictIDs := map[string]bool{}
	for i := 0; i < 3000; i++ {
		spec := js.JobSpec{Tenant: fmt.Sprintf("tenant-%02d", i%30), Name: fmt.Sprint("nightly", i), Cron: "0 0 * * *"}
		strictJob := (i/30)%10 == 0 // 10 of each tenant's 100 jobs
		if strictJob {
			spec.Priority = js.PriorityHigh // 300 jobs must run at midnight sharp
		} else {
			spec.Window = window // 2,700 only need to run "after midnight"
		}
		v, _, _ := store.CreateJob(spec, "")
		if strictJob {
			strictIDs[v.ID] = true
		}
	}
	var nodes []*js.Node
	for i := 1; i <= 2; i++ {
		nodes = append(nodes, js.NewNode(js.NodeConfig{ID: fmt.Sprintf("sched-%d", i), Store: store}))
	}
	eng := &sim.Engine{Clock: clock, Store: store, Nodes: nodes, Workers: 20,
		Duration: func(js.RunLease) time.Duration { return 2 * time.Second }}
	perSec := map[int64]int{}
	var strict, flex, flexDelay []time.Duration
	last := time.Time{}
	eng.OnStart = func(s sim.Start) {
		perSec[s.StartedAt.Unix()]++
		if s.StartedAt.After(last) {
			last = s.StartedAt
		}
		if strictIDs[s.JobID] {
			strict = append(strict, s.Lateness)
		} else {
			flex = append(flex, s.Lateness)
			flexDelay = append(flexDelay, s.StartedAt.Sub(at(0, 0, 0)))
		}
	}
	eng.Run(at(0, 45, 0), at(1, 0, 0))
	res := MidnightResult{Windows: "none", PeakQueued: eng.PeakQueued, Strict: sim.Percentiles(strict),
		Flexible: sim.Percentiles(flex), FlexibleDelay: sim.Percentiles(flexDelay), LastStart: clockStr(last)}
	if window > 0 {
		res.Windows = window.String()
	}
	for _, v := range perSec {
		res.PeakStartsSec = max(res.PeakStartsSec, v)
	}
	return res
}

// OverlapResult is one concurrency policy with a run longer than its period.
type OverlapResult struct {
	Policy     string         `json:"policy"`
	States     map[string]int `json:"runs_by_state"`
	MaxOverlap int            `json:"max_runs_at_once"`
	Started    int            `json:"runs_started"`
}

func overlap(policy string) OverlapResult {
	clock := js.NewManualClock(at(10, 0, 0).Add(-time.Second))
	store := js.NewStore(js.StoreConfig{Clock: clock, Partitions: 1, Visibility: time.Minute})
	job, _, _ := store.CreateJob(js.JobSpec{Tenant: "acme", Name: "export", Cron: "* * * * *", Concurrency: policy,
		Timeout: 10 * time.Minute, Work: js.WorkSpec{Duration: 150 * time.Second}}, "")
	node := js.NewNode(js.NodeConfig{ID: "sched-1", Store: store})
	eng := &sim.Engine{Clock: clock, Store: store, Nodes: []*js.Node{node}, Workers: 10, Heartbeats: true,
		Duration: func(l js.RunLease) time.Duration { return l.Work.Duration }}
	maxBusy := 0
	eng.OnTick = func(time.Time) { maxBusy = max(maxBusy, eng.Busy()) }
	eng.Run(at(10, 4, 30), at(10, 10, 0))
	runs, _ := store.JobRuns(job.ID, 50)
	res := OverlapResult{Policy: policy, States: map[string]int{}, MaxOverlap: maxBusy, Started: len(eng.Starts)}
	for _, r := range runs {
		res.States[r.State]++
	}
	return res
}

// FairnessAndMidnight is worked example 5.
func FairnessAndMidnight() any {
	return map[string]any{
		"fairness_setup": "10 workers, runs of 1 s; tenant bulk enqueues 2,000 one-off jobs for 12:00:00; 9 small " +
			"tenants have 5 jobs each between 12:00:30 and 12:03:30",
		"fairness": []FairnessResult{fairness(js.FairFIFO, 0), fairness(js.FairWFQ, 0), fairness(js.FairWFQ, 5)},
		"midnight_setup": "3,000 daily jobs at 00:00 for 30 tenants: 300 must start at midnight sharp (priority high), " +
			"2,700 accept a window; 2 scheduler nodes, 20 workers, runs of 2 s (10 runs a second)",
		"midnight":      []MidnightResult{midnight(0), midnight(30 * time.Minute)},
		"overlap_setup": "a job every minute whose run takes 150 s, from 10:00 to 10:04",
		"overlap":       []OverlapResult{overlap(js.ConcurrencyAllow), overlap(js.ConcurrencyForbid), overlap(js.ConcurrencyReplace)},
	}
}

// ---------------------------------------------------------------------------
// 6. Workflows (DAGs)
// ---------------------------------------------------------------------------

// StepTrace is one step of a workflow run.
type StepTrace struct {
	Step     string `json:"step"`
	State    string `json:"state"`
	Start    string `json:"start,omitempty"`
	Attempts int    `json:"attempts,omitempty"`
}

func workflowRun(failStep string) (string, []StepTrace, []string) {
	clock := js.NewManualClock(at(1, 59, 58))
	store := js.NewStore(js.StoreConfig{Clock: clock, Partitions: 2, Seed: 3,
		Backoff: js.Backoff{Base: 5 * time.Second, Max: time.Minute, Factor: 2, Jitter: js.JitterFull}})
	dur := map[string]time.Duration{"extract": 30 * time.Second, "transform_a": 60 * time.Second,
		"transform_b": 20 * time.Second, "load": 40 * time.Second, "report": 10 * time.Second}
	steps := []js.StepSpec{{Name: "extract"}, {Name: "transform_a", DependsOn: []string{"extract"}},
		{Name: "transform_b", DependsOn: []string{"extract"}}, {Name: "load", DependsOn: []string{"transform_a", "transform_b"}},
		{Name: "report", DependsOn: []string{"load"}}}
	for i := range steps {
		steps[i].Work.Duration = dur[steps[i].Name]
		steps[i].Work.AlwaysFail = steps[i].Name == failStep
	}
	job, _, err := store.CreateJob(js.JobSpec{Tenant: "acme", Name: "nightly-etl", Cron: "0 2 * * *", MaxAttempts: 2,
		Timeout: 5 * time.Minute, Workflow: steps}, "")
	if err != nil {
		panic(err)
	}
	node := js.NewNode(js.NodeConfig{ID: "sched-1", Store: store})
	eng := &sim.Engine{Clock: clock, Store: store, Nodes: []*js.Node{node}, Workers: 4, Heartbeats: true,
		Duration: func(l js.RunLease) time.Duration { return l.Work.Duration }}
	starts := map[string]string{}
	attempts := map[string]int{}
	var order []string
	eng.Trace = func(ev string, l js.RunLease, now time.Time) {
		if ev == "start" {
			attempts[l.Step]++
			if _, ok := starts[l.Step]; !ok {
				starts[l.Step] = clockStr(now)
				order = append(order, l.Step)
			}
		}
	}
	eng.Run(at(2, 0, 1), at(2, 30, 0))
	runs, _ := store.JobRuns(job.ID, 10)
	wf, _ := store.GetWorkflow(runs[0].WorkflowRun)
	var out []StepTrace
	for _, name := range wf.Order {
		st := wf.Steps[name]
		out = append(out, StepTrace{Step: name, State: st.State, Start: starts[name], Attempts: attempts[name]})
	}
	return wf.State, out, order
}

// WorkflowDAG is worked example 6.
func WorkflowDAG() any {
	okState, okSteps, okOrder := workflowRun("")
	failState, failSteps, _ := workflowRun("transform_b")
	var errs []string
	for _, bad := range [][]js.StepSpec{
		{{Name: "a", DependsOn: []string{"c"}}, {Name: "b", DependsOn: []string{"a"}}, {Name: "c", DependsOn: []string{"b"}}},
		{{Name: "a"}, {Name: "b", DependsOn: []string{"missing"}}},
		{{Name: "a"}, {Name: "a"}},
	} {
		_, err := js.TopoOrder(bad)
		errs = append(errs, err.Error())
	}
	return map[string]any{
		"dag":                      "extract -> (transform_a 60 s, transform_b 20 s) -> load -> report, daily at 02:00, 4 workers, max 2 attempts per step",
		"success":                  map[string]any{"state": okState, "steps": okSteps, "start_order": okOrder},
		"transform_b_always_fails": map[string]any{"state": failState, "steps": failSteps},
		"rejected":                 errs,
	}
}

// ---------------------------------------------------------------------------
// 7. Partitioning, rebalancing and consistency
// ---------------------------------------------------------------------------

func moved(a, b map[int]string) int {
	n := 0
	for p, o := range a {
		if b[p] != o {
			n++
		}
	}
	return n
}

func owners(parts int, nodes []string, modulo bool) map[int]string {
	out := map[int]string{}
	for p := 0; p < parts; p++ {
		if modulo {
			out[p] = nodes[p%len(nodes)]
		} else {
			out[p] = js.PreferredOwner(p, nodes)
		}
	}
	return out
}

func counts(m map[int]string) []int {
	c := map[string]int{}
	for _, o := range m {
		c[o]++
	}
	var out []int
	for _, k := range sim.SortedKeys(c) {
		out = append(out, c[k])
	}
	return out
}

func skew(loads []int) map[string]any {
	total, mx := 0, 0
	for _, l := range loads {
		total += l
		mx = max(mx, l)
	}
	mean := float64(total) / float64(len(loads))
	return map[string]any{"max": mx, "mean": sim.Round1(mean), "max_over_mean": sim.Round3(float64(mx) / mean)}
}

// stale-read and check-then-act races on the job definition
func consistencyRun(replica, versionCheck bool) map[string]any {
	clock := js.NewManualClock(at(10, 0, 0))
	lag := time.Duration(0)
	if replica {
		lag = 5 * time.Second
	}
	store := js.NewStore(js.StoreConfig{Clock: clock, Partitions: 1, ReplicaLag: lag, BugNoVersionCheck: !versionCheck})
	job, _, _ := store.CreateJob(js.JobSpec{Tenant: "acme", Name: "charge-cards", Cron: "* * * * *"}, "")
	node := js.NewNode(js.NodeConfig{ID: "sched-1", Store: store, ReadReplica: replica})
	node.Tick() // takes the partition
	var plans []js.FirePlan
	if replica {
		clock.Set(at(10, 0, 58))
		_, _ = store.PauseJob(job.ID) // the user pauses the job and gets 200 OK
		clock.Set(at(10, 1, 0))
		plans = node.Prepare() // the replica still shows the job active (as of 10:00:55)
	} else {
		clock.Set(at(10, 1, 0))
		plans = node.Prepare()        // reads version 1 from the primary
		_, _ = store.PauseJob(job.ID) // the pause commits between the read and the commit
	}
	node.Commit(plans)
	runs, _ := store.JobRuns(job.ID, 10)
	return map[string]any{"paused_before_commit": true, "runs_created_after_pause": len(runs),
		"rejected_stale_job": store.Metrics().FireRejected.Value("stale_job")}
}

// PartitioningAndConsistency covers checklist items 1 and 2.
func PartitioningAndConsistency() any {
	four := []string{"sched-1", "sched-2", "sched-3", "sched-4"}
	five := append(append([]string(nil), four...), "sched-5")
	three := []string{"sched-1", "sched-3", "sched-4"}
	const parts = 64
	rv4, rv5, rv3 := owners(parts, four, false), owners(parts, five, false), owners(parts, three, false)
	md4, md5, md3 := owners(parts, four, true), owners(parts, five, true), owners(parts, three, true)
	// skew: the day workload partitioned by job id or by tenant
	plans := sim.Workload(100000, true, js.MisfireFireOnce)
	byJob, byTenant := make([]int, parts), make([]int, parts)
	midJob := make([]int, parts)
	for i, p := range plans {
		id := fmt.Sprintf("job-%06d", i+1)
		byJob[js.PartitionOf(id, parts)]++
		byTenant[js.PartitionOfTenant(p.Spec.Tenant, parts)]++
		if p.Spec.Cron == "0 0 * * *" {
			midJob[js.PartitionOf(id, parts)]++
		}
	}
	return map[string]any{
		"partitions": parts,
		"rendezvous": map[string]any{"partitions_per_node_4": counts(rv4), "moved_when_sched_5_joins": moved(rv4, rv5),
			"moved_when_sched_2_leaves": moved(rv4, rv3), "partitions_sched_2_had": counts(rv4)[1]},
		"modulo": map[string]any{"partitions_per_node_4": counts(md4), "moved_when_sched_5_joins": moved(md4, md5),
			"moved_when_sched_2_leaves": moved(md4, md3)},
		"skew_by_job_id":                      skew(byJob),
		"skew_by_tenant":                      skew(byTenant),
		"midnight_due_by_job_id":              skew(midJob),
		"stale_replica_without_version_check": consistencyRun(true, false),
		"stale_replica_with_version_check":    consistencyRun(true, true),
		"pause_race_without_version_check":    consistencyRun(false, false),
		"pause_race_with_version_check":       consistencyRun(false, true),
	}
}

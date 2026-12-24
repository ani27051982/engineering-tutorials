// Package scenarios holds the worked examples of the lesson. Each one runs
// the real code on a manual clock and returns a value that is written to
// tests/regression/golden as JSON, printed by the demo and drawn in the
// images.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"context"
	"fmt"
	"math"
	"math/rand/v2"
	"time"

	cr "tutorials/system-design/caching-layers/cross-region-cache"
	"tutorials/system-design/caching-layers/cross-region-cache/internal/sim"
)

// All returns every example and simulation by golden file name.
func All() map[string]any {
	return map[string]any{
		"stale_refill":           StaleRefill(),
		"invalidation_order":     InvalidationOrder(),
		"remote_marker":          RemoteMarker(),
		"freshness_token":        FreshnessToken(),
		"cold_region_warmup":     ColdRegionWarmup(),
		"lag_simulation":         map[string]any{"workload": sim.Describe(sim.LagSweep()[0]), "results": sim.RunAll(sim.LagSweep())},
		"marker_loss_simulation": MarkerLoss(),
		"region_cut_simulation":  RegionCut(),
		"capacity":               Capacity(),
	}
}

// Step is one line of a trace.
type Step struct {
	AtMs   float64 `json:"at_ms"`
	Where  string  `json:"where"`
	Action string  `json:"action"`
	Result string  `json:"result"`
	Stale  bool    `json:"stale"`
}

// Trace is one variant of an example.
type Trace struct {
	Name  string `json:"name"`
	Steps []Step `json:"steps"`
	// StaleUntilMs is when the region stops answering with the old value.
	StaleUntilMs float64 `json:"stale_until_ms"`
}

// lab is the three-region service on a manual clock: time spent on the
// network moves the clock and lets the replication streams deliver.
type lab struct {
	clock *cr.ManualClock
	svc   *cr.Service
	steps []Step
}

func newLab(lag time.Duration, change func(*cr.RegionConfig)) *lab {
	l := &lab{clock: cr.NewManualClock(cr.Epoch)}
	regions := cr.DefaultRegions(lag)
	for i := range regions {
		change(&regions[i])
	}
	l.svc = must(cr.NewService(cr.ServiceConfig{Regions: regions, Items: 2, DBLatency: sim.DBTime, Clock: l.clock, Sleep: func(_ context.Context, d time.Duration) {
		l.clock.Advance(d)
		l.svc.Pump()
	}}))
	return l
}

// must is for calls that cannot fail in the examples: their configurations
// are fixed, their keys exist and their links are up.
func must[T any](v T, err error) T {
	if err != nil {
		panic(err)
	}
	return v
}

func same(*cr.RegionConfig) {}

func (l *lab) now() float64 { return ms(l.clock.Now().Sub(cr.Epoch)) }

func (l *lab) at(d time.Duration) {
	l.clock.Set(cr.Epoch.Add(d))
	l.svc.Pump()
}

func (l *lab) note(at float64, where, action, result string, stale bool) {
	l.steps = append(l.steps, Step{AtMs: at, Where: where, Action: action, Result: result, Stale: stale})
}

// get reads key and notes how it was answered.
func (l *lab) get(region, mode, key string, token int64, who string) cr.Answer {
	p := must(cr.ParseMode(mode))
	start := l.now()
	a := must(l.svc.Get(context.Background(), l.svc.Region(region), p, key, token, false))
	why := ""
	if a.Why != "" {
		why = ", " + a.Why
	}
	l.note(start, region, who+" reads "+key, fmt.Sprintf("version %d (%s%s, %g ms)", a.Version, a.Source, why, l.now()-start), a.Stale)
	return a
}

// put writes key and notes the answer.
func (l *lab) put(region, mode, key string, token int64, who string) cr.Answer {
	p := must(cr.ParseMode(mode))
	start := l.now()
	a := must(l.svc.Put(context.Background(), l.svc.Region(region), p, key, "new value", token))
	l.note(start, region, who+" writes "+key, fmt.Sprintf("version %d committed in us-east, answer after %g ms", a.Version, l.now()-start), false)
	return a
}

// staleUntil reads key every 20 ms from the lab's current time on and
// returns when the answers stop being old. The reads are ordinary ones, so
// they refill the cache like any user's would.
func (l *lab) staleUntil(region, mode, key string, limit time.Duration) float64 {
	p := must(cr.ParseMode(mode))
	last := 0.0
	for l.clock.Now().Before(cr.Epoch.Add(limit)) {
		if must(l.svc.Get(context.Background(), l.svc.Region(region), p, key, 0, false)).Stale {
			last = l.now()
		}
		l.clock.Advance(20 * time.Millisecond)
		l.svc.Pump()
	}
	return last
}

// StaleRefill is example 1: the old value comes back after the delete.
func StaleRefill() map[string]any {
	run := func(name string, plain, streamDeletes bool) Trace {
		play := func(l *lab) {
			l.svc.Region("eu-west").DropDeletes(!streamDeletes)
			l.get("eu-west", cr.ModeNone, "item-0", 0, "anyone")
			l.at(100 * time.Millisecond)
			l.put("eu-west", cr.ModeNone, "item-0", 0, "Asha")
			l.at(200 * time.Millisecond)
			l.get("us-east", cr.ModeNone, "item-0", 0, "anyone")
			l.get("eu-west", cr.ModeNone, "item-0", 0, "Asha")
		}
		cfg := func(c *cr.RegionConfig) { c.PlainDeletes = plain }
		l := newLab(2*time.Second, cfg)
		play(l)
		for _, t := range []time.Duration{time.Second, 3 * time.Second, 30 * time.Second, 61 * time.Second} {
			l.at(t)
			l.get("eu-west", cr.ModeNone, "item-0", 0, "Asha")
		}
		probe := newLab(2*time.Second, cfg)
		play(probe)
		return Trace{Name: name, Steps: l.steps, StaleUntilMs: probe.staleUntil("eu-west", cr.ModeNone, "item-0", 70*time.Second)}
	}
	return map[string]any{
		"setup": "item-0 is cached in eu-west; replication lag 2 s, cache TTL 60 s; Asha writes from eu-west (80 ms from the main region) and reads again",
		"runs": []Trace{
			run("only the writer's region deletes its cache entry", true, false),
			run("the replication stream also carries the delete", true, true),
			run("deletes carry the write's version", false, true),
		},
	}
}

// InvalidationOrder is example 2: the same delete, sent three ways.
func InvalidationOrder() map[string]any {
	const ttl = time.Minute
	type arrival struct {
		at     time.Duration
		delete bool
	}
	run := func(name string, versioned bool, order []arrival, reads []time.Duration) Trace {
		db := cr.NewMain()
		db.Write("item-0", "old", cr.Epoch)
		r := cr.NewRegion(cr.RegionConfig{Name: "eu-west", TTL: ttl, PlainDeletes: !versioned}, db, cr.Epoch)
		r.PauseStream() // the example hands over the two halves of the record itself
		c := db.Write("item-0", "new", cr.Epoch)
		tr := Trace{Name: name}
		note := func(at time.Duration, action, result string, stale bool) {
			tr.Steps = append(tr.Steps, Step{AtMs: ms(at), Where: "eu-west", Action: action, Result: result, Stale: stale})
		}
		apply := func(a arrival) {
			if a.delete {
				r.ApplyDelete(c, cr.Epoch.Add(a.at))
				note(a.at, "the delete arrives", "cache entry removed", false)
			} else {
				r.ApplyRow(c)
				note(a.at, "the row change arrives", "replica has version 2", false)
			}
		}
		for _, at := range reads {
			for len(order) > 0 && order[0].at <= at {
				apply(order[0])
				order = order[1:]
			}
			now := cr.Epoch.Add(at)
			d := r.Lookup(cr.Protection{}, "item-0", 0, 0, now)
			row, from := d.Entry.Row, "cache"
			if d.Action == cr.ActLocal {
				var asOf int64
				row, asOf = r.ReadLocal("item-0")
				from = "replica, " + string(r.Fill(row, asOf, now))
			}
			stale := row.Version < c.Pos
			note(at, "a user reads item-0", fmt.Sprintf("version %d (%s)", row.Version, from), stale)
			if stale {
				tr.StaleUntilMs = ms(at)
			}
		}
		// An old entry that is still cached after the last arrival has no
		// delete coming: only its TTL ends it.
		if e, ok := r.Peek("item-0", cr.Epoch.Add(reads[len(reads)-1])); ok && e.Version < c.Pos {
			tr.StaleUntilMs = ms(e.ExpiresAt.Sub(cr.Epoch))
		}
		return tr
	}
	reads := []time.Duration{100 * time.Millisecond, 1001 * time.Millisecond, 2 * time.Second}
	early := []arrival{{40 * time.Millisecond, true}, {time.Second, false}}
	return map[string]any{
		"setup": "item-0 changes from version 1 to 2 in the main region at 0 ms; the row reaches eu-west's replica after 1 s; TTL 60 s",
		"runs": []Trace{
			run("web server broadcasts the delete, it overtakes the row", false, early, reads),
			run("in the stream, but the delete is applied before the row", false, []arrival{{time.Second, true}, {1002 * time.Millisecond, false}}, reads),
			run("in the stream, row first and then the delete", false, []arrival{{time.Second, false}, {1002 * time.Millisecond, true}}, reads),
			run("early broadcast that carries the version", true, early, reads),
		},
	}
}

// RemoteMarker is example 3: a marker's life, and two writers on one key.
func RemoteMarker() map[string]any {
	l := newLab(2*time.Second, same)
	eu := l.svc.Region("eu-west")
	marks := func(when string) {
		l.note(l.now(), "eu-west", when, fmt.Sprintf("markers set: %d, replica has version %d", eu.Stats(l.clock.Now()).Markers, rowVersion(eu, "item-0")), false)
	}
	l.get("eu-west", cr.ModeMarker, "item-0", 0, "anyone")
	l.at(100 * time.Millisecond)
	a := l.put("eu-west", cr.ModeMarker, "item-0", 0, "Asha")
	marks("after the write")
	l.at(200 * time.Millisecond)
	l.get("eu-west", cr.ModeMarker, "item-0", a.Token, "Asha")
	l.get("eu-west", cr.ModeMarker, "item-0", 0, "Ben")
	l.at(time.Second)
	eu.Flush()
	l.note(l.now(), "eu-west", "the cache node restarts", "entries gone, markers live elsewhere", false)
	l.get("eu-west", cr.ModeMarker, "item-0", 0, "Ben")
	l.at(1200 * time.Millisecond)
	l.get("ap-south", cr.ModeMarker, "item-0", 0, "Chen")
	l.at(2200 * time.Millisecond)
	marks("the row change has arrived")
	eu.Flush()
	l.get("eu-west", cr.ModeMarker, "item-0", 0, "Ben")

	two := func(name string, unsafe bool) Trace {
		l := newLab(time.Second, func(c *cr.RegionConfig) { c.UnsafeMarkers = unsafe })
		l.put("eu-west", cr.ModeMarker, "item-0", 0, "Asha")
		l.at(500 * time.Millisecond)
		b := l.put("eu-west", cr.ModeMarker, "item-0", 0, "Ben")
		tr := Trace{Name: name}
		for _, t := range []time.Duration{900 * time.Millisecond, 1100 * time.Millisecond, 1400 * time.Millisecond, 1700 * time.Millisecond} {
			l.at(t)
			// The entry is evicted between reads, so each read has to decide again.
			l.svc.Region("eu-west").Flush()
			if a := l.get("eu-west", cr.ModeMarker, "item-0", b.Token, "Ben"); a.Stale {
				tr.StaleUntilMs = l.now()
			}
		}
		tr.Steps = l.steps
		return tr
	}
	return map[string]any{
		"setup":             "mode marker; replication lag 2 s; eu-west is 80 ms from the main region",
		"steps":             l.steps,
		"two_writers_setup": "Asha and Ben write the same key from eu-west 500 ms apart; lag 1 s, so Asha's change arrives while Ben's is still on its way",
		"two_writers": []Trace{
			two("any delete of the key clears the marker", true),
			two("only the awaited version clears the marker", false),
		},
	}
}

func rowVersion(r *cr.Region, key string) int64 {
	row, _ := r.ReadLocal(key)
	return row.Version
}

// FreshnessToken is example 4: the writer moves to another region.
func FreshnessToken() map[string]any {
	l := newLab(2*time.Second, same)
	l.get("ap-south", cr.ModeToken, "item-0", 0, "anyone")
	l.get("ap-south", cr.ModeToken, "item-1", 0, "anyone")
	l.at(100 * time.Millisecond)
	a := l.put("eu-west", cr.ModeBoth, "item-0", 0, "Asha")
	l.at(300 * time.Millisecond)
	l.get("ap-south", cr.ModeMarker, "item-0", 0, "Asha, with markers only,")
	token := fmt.Sprintf("Asha, with token %d,", a.Token)
	l.get("ap-south", cr.ModeToken, "item-0", a.Token, token)
	l.get("ap-south", cr.ModeToken, "item-0", a.Token, token)
	l.get("ap-south", cr.ModeToken, "item-1", a.Token, token)
	l.get("ap-south", cr.ModeToken, "item-0", 0, "Chen, without a token,")
	l.at(3 * time.Second)
	l.get("ap-south", cr.ModeToken, "item-1", a.Token, token)

	w := newLab(100*time.Millisecond, same)
	b := w.put("eu-west", cr.ModeToken, "item-0", 0, "Asha")
	w.get("ap-south", cr.ModeToken, "item-0", b.Token, fmt.Sprintf("Asha, with token %d,", b.Token))

	bogus := newLab(2*time.Second, same)
	x := bogus.get("ap-south", cr.ModeToken, "item-0", 999, "a client with token 999")
	return map[string]any{
		"setup":       "Asha writes in eu-west and continues in ap-south (190 ms from the main region); replication lag 2 s",
		"steps":       l.steps,
		"short_lag":   map[string]any{"setup": "the same with a lag of 100 ms: shorter than the trip, so the read waits for the replica", "steps": w.steps},
		"bogus_token": map[string]any{"steps": bogus.steps, "token_sent": 999, "token_returned": x.Token},
	}
}

// ColdRegionWarmup is example 5: ap-south starts with an empty cache and
// copies misses from eu-west's cache.
func ColdRegionWarmup() map[string]any {
	run := func(name string, holdOff time.Duration, versioned bool, euLag, readAt time.Duration) map[string]any {
		db := cr.NewMain()
		db.Write("item-0", "old", cr.Epoch)
		warm := cr.NewRegion(cr.RegionConfig{Name: "eu-west", Lag: euLag}, db, cr.Epoch)
		cold := cr.NewRegion(cr.RegionConfig{Name: "ap-south", Lag: 100 * time.Millisecond, HoldOff: holdOff, PlainDeletes: !versioned}, db, cr.Epoch)
		row, asOf := warm.ReadLocal("item-0")
		warm.Fill(row, asOf, cr.Epoch)
		c := db.Write("item-0", "new", cr.Epoch)
		now := cr.Epoch.Add(190 * time.Millisecond)
		cold.Pump(now)
		cold.FinishWrite(cold.BeginWrite(cr.Protection{}, "item-0", now), c.Pos, now)
		now = cr.Epoch.Add(readAt)
		warm.Pump(now)
		e, inWarm := warm.Peek("item-0", now)
		add := "eu-west has no entry"
		if inWarm {
			add = string(cold.AddFromPeer(e, now))
		}
		if add != string(cr.Stored) { // read the database copy instead
			row, asOf := cold.ReadLocal("item-0")
			cold.Fill(row, asOf, now)
		}
		got, _ := cold.Peek("item-0", now)
		wrong := 0.0
		if got.Version < c.Pos {
			wrong = got.ExpiresAt.Sub(now).Seconds()
		}
		return map[string]any{"name": name, "hold_off_s": holdOff.Seconds(), "eu_west_delete_after_ms": ms(euLag), "read_at_ms": ms(readAt),
			"copy_from_eu_west": add, "cached_version": got.Version, "wrong_for_s": wrong}
	}
	const s = time.Second
	return map[string]any{
		"setup": "item-0 changes to version 2 at 0 ms, written from ap-south, whose own delete is done at 190 ms; eu-west still caches version 1 until its delete arrives; later a user in ap-south misses and ap-south copies from eu-west",
		"runs": []map[string]any{
			run("no guard", 0, false, s, 250*time.Millisecond),
			run("hold-off 2 s", 2*s, false, s, 250*time.Millisecond),
			run("hold-off 2 s, slow delete", 2*s, false, 3*s, 2500*time.Millisecond),
			run("versions, slow delete", 0, true, 3*s, 2500*time.Millisecond),
		},
		"sweep_setup": "20,000 changed keys; the warm region's delete takes 0.2 s at the median with a long tail (log-normal, sigma 1.2); the next read in the cold region comes after 1 s on average",
		"sweep":       holdOffSweep(),
	}
}

// holdOffSweep measures how many old values each guard lets in, and how
// many copies it refuses that would have been fine.
func holdOffSweep() []map[string]any {
	var out []map[string]any
	add := func(name string, holdOff time.Duration, versioned bool) {
		const n = 20000
		rng := rand.New(rand.NewPCG(5, 5))
		cache := cr.NewCache(time.Hour, time.Hour, holdOff, 0)
		wrong, refusedOld, refusedGood := 0, 0, 0
		for i := 0; i < n; i++ {
			key := fmt.Sprintf("item-%d", i)
			pos := int64(0)
			if versioned {
				pos = 2
			}
			cache.Delete(key, pos, cr.Epoch)
			deleteAfter := 0.2 * math.Exp(1.2*rng.NormFloat64())
			readAfter := rng.ExpFloat64()
			version := int64(2) // the warm region has loaded the new value
			if readAfter < deleteAfter {
				version = 1
			}
			got := cache.Add(cr.Row{Key: key, Version: version}, version, cr.Epoch.Add(time.Duration(readAfter*1e9)))
			switch {
			case got == cr.Stored && version == 1:
				wrong++
			case got != cr.Stored && version == 1:
				refusedOld++
			case got != cr.Stored:
				refusedGood++
			}
		}
		out = append(out, map[string]any{"guard": name, "wrong_entries": wrong, "refused_old": refusedOld, "refused_good": refusedGood})
	}
	add("no guard", 0, false)
	for _, h := range []time.Duration{500 * time.Millisecond, time.Second, 2 * time.Second, 5 * time.Second} {
		add("hold-off "+h.String(), h, false)
	}
	add("versions", 0, true)
	return out
}

// MarkerLoss is the first failure simulation.
func MarkerLoss() map[string]any {
	return map[string]any{
		"workload": sim.Describe(sim.MarkerLoss()[0]),
		"timeline_s": map[string]float64{"replication_stalls": sim.SpikeFrom.Seconds(), "markers_lost": sim.MarkersLost.Seconds(),
			"replication_resumes": sim.SpikeTo.Seconds(), "deletes_arrive_again": sim.DeletesBack.Seconds(), "ttl": sim.LossTTL.Seconds()},
		"results": sim.RunAll(sim.MarkerLoss()),
	}
}

// RegionCut is the second failure simulation.
func RegionCut() map[string]any {
	return map[string]any{
		"workload":   sim.Describe(sim.RegionCut()[0]),
		"timeline_s": map[string]float64{"cut_off": sim.CutFrom.Seconds(), "connected": sim.CutTo.Seconds(), "staleness_limit": sim.StaleLimit.Seconds()},
		"results":    sim.RunAll(sim.RegionCut()),
	}
}

// Capacity plans the simulated load and 10 and 100 times that.
func Capacity() map[string]any {
	in := cr.PlanInput{ReadsPerSec: 1000, WritesPerSec: 30, RemoteWriteShare: 1.0 / 3, Lag: time.Second, RTT: 190 * time.Millisecond,
		RecordBytes: 500, MarkerBytes: 200, ApplyPerSec: 2000, Cut: 10 * time.Minute}
	var rows []map[string]any
	for _, x := range []float64{1, 10, 100} {
		i := in
		i.ReadsPerSec, i.WritesPerSec = in.ReadsPerSec*x, in.WritesPerSec*x
		rows = append(rows, map[string]any{"scale": x, "reads_per_s": i.ReadsPerSec, "writes_per_s": i.WritesPerSec, "plan": cr.NewPlan(i)})
	}
	return map[string]any{
		"setup": "one remote region 190 ms away that starts a third of the writes; lag 1 s; 500 bytes per log record, 200 per marker; a stream applies 2,000 records/s; a cut of 10 minutes",
		"rows":  rows,
	}
}

func ms(d time.Duration) float64 { return float64(d) / float64(time.Millisecond) }

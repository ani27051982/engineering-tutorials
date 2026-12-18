// The due-index measurement: 100,000 jobs, 10 simulated minutes of 1 s
// scheduler ticks, through the naive scan, the heap and the minute-bucket
// index. The cost model is "entries looked at" (rows read), which does not
// depend on the machine; the load test also prints wall-clock time per
// tick, which does.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"fmt"
	"time"

	js "tutorials/system-design/full-systems/job-scheduler"
)

// IndexConfig is the due-index workload.
type IndexConfig struct {
	Jobs    int           `json:"jobs"`
	Minutes int           `json:"minutes"`
	Tick    time.Duration `json:"-"`
}

// DefaultIndexConfig is 100,000 jobs for 10 minutes with 1 s ticks.
func DefaultIndexConfig() IndexConfig {
	return IndexConfig{Jobs: 100000, Minutes: 10, Tick: time.Second}
}

// IndexResult is one index's cost.
type IndexResult struct {
	Index           string  `json:"index"`
	Ticks           int     `json:"ticks"`
	DueFound        int     `json:"due_found"`
	Examined        uint64  `json:"entries_examined"`
	ExaminedPerTick float64 `json:"examined_per_tick"`
	ExaminedPerDue  float64 `json:"examined_per_due_job"`
	RowsPerDay      float64 `json:"rows_read_per_day_millions"`
	WallMicrosTick  float64 `json:"wall_us_per_tick,omitempty"` // machine dependent: load test only
}

// indexPeriod gives each job a period: 2% every minute, 8% every 5
// minutes, 30% hourly, 60% daily, with a random phase.
func indexPeriod(i int) (period, phase time.Duration) {
	u := Hash(fmt.Sprint(i), "period") % 100
	switch {
	case u < 2:
		period = time.Minute
	case u < 10:
		period = 5 * time.Minute
	case u < 40:
		period = time.Hour
	default:
		period = 24 * time.Hour
	}
	return period, time.Duration(Hash(fmt.Sprint(i), "phase")%uint64(period/time.Second)) * time.Second
}

// MeasureIndex runs the workload through one index.
func MeasureIndex(name string, idx js.DueIndex, cfg IndexConfig, timed bool) IndexResult {
	periods := make([]time.Duration, cfg.Jobs)
	ids := make([]string, cfg.Jobs)
	start := js.Epoch
	for i := 0; i < cfg.Jobs; i++ {
		p, ph := indexPeriod(i)
		periods[i] = p
		ids[i] = fmt.Sprintf("job-%06d", i+1)
		idx.Set(ids[i], start.Add(ph))
	}
	byID := make(map[string]time.Duration, cfg.Jobs)
	for i, id := range ids {
		byID[id] = periods[i]
	}
	res := IndexResult{Index: name}
	base := idx.Examined()
	wall := time.Now()
	ticks := int(time.Duration(cfg.Minutes) * time.Minute / cfg.Tick)
	for t := 0; t < ticks; t++ {
		now := start.Add(time.Duration(t) * cfg.Tick)
		due := idx.Due(now, 0)
		res.DueFound += len(due)
		for _, e := range due {
			idx.Set(e.JobID, e.Due.Add(byID[e.JobID]))
		}
	}
	elapsed := time.Since(wall)
	res.Ticks = ticks
	res.Examined = idx.Examined() - base
	res.ExaminedPerTick = Round1(float64(res.Examined) / float64(ticks))
	if res.DueFound > 0 {
		res.ExaminedPerDue = Round1(float64(res.Examined) / float64(res.DueFound))
	}
	res.RowsPerDay = Round1(res.ExaminedPerTick * 86400 / 1e6)
	if timed {
		res.WallMicrosTick = Round1(float64(elapsed.Microseconds()) / float64(ticks))
	}
	return res
}

// MeasureIndexes runs every index.
func MeasureIndexes(cfg IndexConfig, timed bool) []IndexResult {
	return []IndexResult{
		MeasureIndex("naive scan of every job", js.NewScanIndex(), cfg, timed),
		MeasureIndex("min-heap (in memory)", js.NewHeapIndex(), cfg, timed),
		MeasureIndex("minute buckets (due_index table)", js.NewBucketIndex(time.Minute), cfg, timed),
		MeasureIndex("second buckets", js.NewBucketIndex(time.Second), cfg, timed),
	}
}

// DueIndexComparison is the golden form (no wall-clock numbers).
func DueIndexComparison(cfg IndexConfig) map[string]any {
	return map[string]any{
		"workload": fmt.Sprintf("%s jobs (2%% every minute, 8%% every 5 minutes, 30%% hourly, 60%% daily), %d minutes of 1 s ticks",
			Thousands(cfg.Jobs), cfg.Minutes),
		"results": MeasureIndexes(cfg, false),
	}
}

// IndexTable formats index results.
func IndexTable(rs []IndexResult) string {
	t := &Table{Head: []string{"index", "due found", "examined/tick", "examined/due job", "rows read/day", "us/tick (this machine)"}}
	for _, r := range rs {
		t.Add(r.Index, r.DueFound, fmt.Sprintf("%.1f", r.ExaminedPerTick), fmt.Sprintf("%.1f", r.ExaminedPerDue),
			fmt.Sprintf("%.1f M", r.RowsPerDay), fmt.Sprintf("%.1f", r.WallMicrosTick))
	}
	return t.String()
}

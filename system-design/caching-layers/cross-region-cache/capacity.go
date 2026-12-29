// Capacity planning: the few multiplications that size the stream, the
// marker pool and the catch-up after a cut, kept in code so that the
// README's table is computed and tested like everything else.
//
// Author: Animesh Kumar Dubey

package crossregion

import (
	"math"
	"time"
)

// PlanInput describes the load on a deployment.
type PlanInput struct {
	ReadsPerSec      float64       // in one remote region
	WritesPerSec     float64       // in all regions together
	RemoteWriteShare float64       // share of the writes that start in this remote region
	Lag              time.Duration // replication lag to plan for
	RTT              time.Duration // to the main region
	RecordBytes      int           // one log record: row, key and overhead
	MarkerBytes      int           // one marker in memory
	ApplyPerSec      float64       // records per second that one stream can apply
	Cut              time.Duration // the longest cut-off to recover from
}

// Plan is what that load needs in one remote region.
type Plan struct {
	MarkersLive    int     `json:"markers_live"` // Little's law: arrival rate x time in the system
	MarkerKB       float64 `json:"marker_kb"`
	StreamMbps     float64 `json:"stream_mbit_s"`         // log records shipped to the region
	Streams        int     `json:"streams"`               // parallel streams, each kept below 70% busy
	BacklogAtCut   int     `json:"backlog_records"`       // records waiting when the cut ends
	CatchUpS       float64 `json:"catch_up_s"`            // time to drain them while new ones arrive
	AlwaysMainOpen float64 `json:"always_main_in_flight"` // long-distance reads in flight if every read went to the main region
}

// NewPlan computes a Plan.
func NewPlan(in PlanInput) Plan {
	// A marker is set when the write leaves. The write commits half a trip
	// later and is applied here one lag after that, but the marker never goes
	// before the answer is back.
	life := max(in.RTT/2+in.Lag, in.RTT)
	markers := in.WritesPerSec * in.RemoteWriteShare * life.Seconds()
	streams := math.Ceil(in.WritesPerSec / (0.7 * in.ApplyPerSec))
	backlog := in.WritesPerSec * in.Cut.Seconds()
	one := func(v float64) float64 { return math.Round(v*10) / 10 }
	return Plan{
		MarkersLive:    int(math.Ceil(markers)),
		MarkerKB:       one(markers * float64(in.MarkerBytes) / 1000),
		StreamMbps:     math.Round(in.WritesPerSec*float64(in.RecordBytes)*8/1e4) / 100,
		Streams:        int(streams),
		BacklogAtCut:   int(backlog),
		CatchUpS:       one(backlog / (streams*in.ApplyPerSec - in.WritesPerSec)),
		AlwaysMainOpen: one(in.ReadsPerSec * in.RTT.Seconds()),
	}
}

// Unit tests for capacity.go: the capacity plan.
//
// Author: Animesh Kumar Dubey

package crossregion

import (
	"testing"
	"time"
)

func TestNewPlan(t *testing.T) {
	in := PlanInput{ReadsPerSec: 1000, WritesPerSec: 100, RemoteWriteShare: 0.5, Lag: 1800 * time.Millisecond, RTT: 200 * time.Millisecond,
		RecordBytes: 1000, MarkerBytes: 100, ApplyPerSec: 200, Cut: 100 * time.Second}
	// 50 writes/s x (half a trip + the lag) = 50 x 1.9 s; 100 x 8,000 bits; 100 of 140 records/s; 10,000 records at 100/s net; 1,000 x 0.2 s.
	want := Plan{MarkersLive: 95, MarkerKB: 9.5, StreamMbps: 0.8, Streams: 1, BacklogAtCut: 10000, CatchUpS: 100, AlwaysMainOpen: 200}
	if got := NewPlan(in); got != want {
		t.Fatalf("got  %+v\nwant %+v", got, want)
	}
	in.Lag = 50 * time.Millisecond // shorter than the way back: the marker waits for the answer, a whole trip
	if got := NewPlan(in); got.MarkersLive != 10 {
		t.Fatalf("%d markers for 50 writes/s x 0.2 s", got.MarkersLive)
	}
	in.WritesPerSec = 141 // over 70% of one stream
	if got := NewPlan(in); got.Streams != 2 {
		t.Fatalf("%d streams for 141 writes/s at 200 applies/s each", got.Streams)
	}
}

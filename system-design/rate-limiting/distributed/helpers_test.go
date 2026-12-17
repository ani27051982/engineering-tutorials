// Shared helpers for the distributed package's unit tests.
//
// Author: Animesh Kumar Dubey

package distributed

import (
	"time"

	ratelimit "tutorials/system-design/rate-limiting"
)

var t0 = time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)

// perSecond is a GCRA policy of n per second with burst n.
func perSecond(n int) ratelimit.GCRAPolicy { return ratelimit.NewGCRAPolicy(float64(n), n) }

// fixedNet is a network with a constant round trip.
type fixedNet time.Duration

func (f fixedNet) Trip(time.Time) (time.Duration, bool) { return time.Duration(f), true }

// downNet never answers.
type downNet struct{}

func (downNet) Trip(time.Time) (time.Duration, bool) { return 0, false }

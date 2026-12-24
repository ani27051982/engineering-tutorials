// The replication stream of one region: a cursor into the main database's
// commit log plus a model of the link. It decides when each record arrives;
// Region decides what to do with it. Records arrive in log order, never
// faster than the replica can apply them, and not at all while the stream
// is paused.
//
// Author: Animesh Kumar Dubey

package crossregion

import (
	"hash/fnv"
	"strconv"
	"time"
)

// Stream delivers the main database's log to one region. Region guards it.
type Stream struct {
	main   *Main
	name   string
	pos    int64         // last record delivered
	lag    time.Duration // commit to apply, on an idle link
	jitter float64       // each record's lag varies by up to this share, both ways
	gap    time.Duration // shortest time between two applies

	paused    bool
	resumedAt time.Time
	lastApply time.Time
	freshAsOf time.Time // everything committed before this has been applied
}

// NewStream starts a stream after position pos at start.
func NewStream(main *Main, name string, pos int64, lag time.Duration, jitter float64, gap time.Duration, start time.Time) *Stream {
	return &Stream{main: main, name: name, pos: pos, lag: lag, jitter: jitter, gap: gap, resumedAt: start.Add(-lag), freshAsOf: start.Add(-lag)}
}

// arrival is when record c can be applied. The jitter comes from a hash of
// the position, so it does not depend on when or how often anyone asks.
func (s *Stream) arrival(c Change) time.Time {
	sent := c.At
	if s.resumedAt.After(sent) {
		sent = s.resumedAt // it sat in the main region until the stream came back
	}
	lag := s.lag
	if s.jitter > 0 {
		h := fnv.New32a()
		_, _ = h.Write([]byte(s.name + "/" + strconv.FormatInt(c.Pos, 10)))
		lag += time.Duration(float64(lag) * s.jitter * (float64(h.Sum32()%2001)/1000 - 1))
	}
	at := sent.Add(lag)
	if earliest := s.lastApply.Add(s.gap); at.Before(earliest) {
		at = earliest // in order, and no faster than the replica applies
	}
	return at
}

// Next returns the next record if it has arrived by now, with its arrival
// time, and moves the cursor past it. When nothing more has arrived it
// updates how fresh the region is.
func (s *Stream) Next(now time.Time) (Change, time.Time, bool) {
	if s.paused {
		return Change{}, time.Time{}, false
	}
	c, pending := s.main.Next(s.pos)
	if pending {
		if at := s.arrival(c); !at.After(now) {
			s.pos, s.lastApply = c.Pos, at
			return c, at, true
		}
	}
	// Idle streams carry heartbeats, so a region without new records still
	// knows how fresh it is. A heartbeat travels as slowly as a record.
	if !now.Before(s.resumedAt.Add(s.lag)) {
		fresh := now.Add(-s.lag)
		if pending && c.At.Before(fresh) {
			fresh = c.At
		}
		if fresh.After(s.freshAsOf) {
			s.freshAsOf = fresh
		}
	}
	return Change{}, time.Time{}, false
}

// Age is how far behind the main region the region may be: the time since
// the last moment whose commits it is sure to have applied.
func (s *Stream) Age(now time.Time) time.Duration { return now.Sub(s.freshAsOf) }

// Backlog is the number of committed records not applied yet.
func (s *Stream) Backlog() int64 { return s.main.Pos() - s.pos }

// SetLag changes the link's lag for records that have not arrived yet.
func (s *Stream) SetLag(lag time.Duration) { s.lag = lag }

// Pause stops delivery: a cut link, or a replica that is stuck.
func (s *Stream) Pause() { s.paused = true }

// Resume starts delivery again at now, from the record after the last one
// applied.
func (s *Stream) Resume(now time.Time) {
	if s.paused {
		s.paused, s.resumedAt = false, now
	}
}

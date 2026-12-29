// Region is one region's state machine: its database copy, its cache, its
// markers and its replication stream, behind one lock. It decides where a
// read is answered but never sleeps or calls anyone, so the HTTP service
// (real time) and the simulation (virtual time) run exactly this code.
//
// Author: Animesh Kumar Dubey

package crossregion

import (
	"sync"
	"time"
)

// Action is what a read has to do next.
type Action string

// The actions Lookup can ask for.
const (
	ActCache Action = "cache" // answer from the cache entry in the decision
	ActLocal Action = "local" // read the local database copy, then Fill
	ActWait  Action = "wait"  // the replica is almost there: ask again after PollEvery
	ActMain  Action = "main"  // read the main region, then Fill
)

// Why a read goes to the main region, or waits for the replica.
const (
	WhyAlways = "always"  // mode main
	WhyMarker = "marker"  // a remote marker for the key
	WhyToken  = "token"   // nothing local is as new as the user's token
	WhyTooOld = "too_old" // the whole region is older than its staleness limit
)

// PollEvery is how often a waiting read looks again.
const PollEvery = 5 * time.Millisecond

// Decision is Lookup's answer.
type Decision struct {
	Action Action
	Entry  Entry  // for ActCache
	Why    string // for ActMain and ActWait
}

// RegionConfig configures NewRegion. Zero durations get the defaults shown.
type RegionConfig struct {
	Name          string
	IsMain        bool          // the main region reads the main database itself
	RTT           time.Duration // round trip to the main region
	Lag           time.Duration // commit to apply on a healthy stream
	Jitter        float64       // share by which each record's lag varies
	ApplyGap      time.Duration // shortest time between two applies of the replica
	TTL           time.Duration // cache entries (60 s)
	FloorTTL      time.Duration // how long a delete refuses older fills (60 s)
	HoldOff       time.Duration // how long a delete refuses copies from another cache (0: off)
	MarkerTTL     time.Duration // how long a write with an unknown outcome keeps its marker (30 s); longer than any write takes
	StaleLimit    time.Duration // do not answer locally when further behind than this (0: no limit)
	UnsafeMarkers bool          // clear a marker on any delete of its key (to show the bug)
	PlainDeletes  bool          // deletes carry no version (to show the bug)
}

// Region is one region. It is safe for concurrent use.
type Region struct {
	mu          sync.Mutex
	cfg         RegionConfig
	copy        Copy
	replica     *Replica // nil in the main region
	stream      *Stream
	cache       *Cache
	markers     *Markers
	dropDeletes bool
	applied     int64
	lostDeletes int64
}

// NewRegion creates a region that has everything main has at start.
func NewRegion(cfg RegionConfig, main *Main, start time.Time) *Region {
	cfg.TTL = orDefault(cfg.TTL, time.Minute)
	cfg.FloorTTL = orDefault(cfg.FloorTTL, time.Minute)
	cfg.MarkerTTL = orDefault(cfg.MarkerTTL, 30*time.Second)
	rows, pos := main.Snapshot()
	r := &Region{cfg: cfg, cache: NewCache(cfg.TTL, cfg.FloorTTL, cfg.HoldOff, pos), markers: NewMarkers(cfg.MarkerTTL, cfg.UnsafeMarkers)}
	if cfg.IsMain {
		// The main region follows the log too, with no lag, but only for the
		// deletes: that keeps them in commit order when writes finish out of order.
		r.copy, r.stream = main, NewStream(main, cfg.Name, pos, 0, 0, 0, start)
		return r
	}
	r.replica = NewReplica(rows, pos)
	r.copy, r.stream = r.replica, NewStream(main, cfg.Name, pos, cfg.Lag, cfg.Jitter, cfg.ApplyGap, start)
	return r
}

func orDefault(d, def time.Duration) time.Duration {
	if d <= 0 {
		return def
	}
	return d
}

// Name returns the region's name.
func (r *Region) Name() string { return r.cfg.Name }

// IsMain reports whether this is the main region.
func (r *Region) IsMain() bool { return r.cfg.IsMain }

// RTT returns the round trip to the main region.
func (r *Region) RTT() time.Duration { return r.cfg.RTT }

// Pump applies every log record that has arrived by now and returns how
// many there were.
func (r *Region) Pump(now time.Time) int {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.markers.Expire(now)
	for n := 0; ; n++ {
		c, at, ok := r.stream.Next(now)
		if !ok {
			return n
		}
		r.applyRow(c)
		r.applyDelete(c, at)
		r.applied++
	}
}

// ApplyRow applies only the row change of c, and ApplyDelete only its cache
// delete. Pump always does the row first. The worked examples call the two
// halves themselves to show what the other order does.
func (r *Region) ApplyRow(c Change) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.applyRow(c)
}

// ApplyDelete applies the cache delete of c and clears its marker.
func (r *Region) ApplyDelete(c Change, now time.Time) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.applyDelete(c, now)
}

func (r *Region) applyRow(c Change) {
	if r.replica != nil {
		r.replica.Apply(c)
	}
}

func (r *Region) applyDelete(c Change, now time.Time) {
	if r.dropDeletes {
		r.lostDeletes++
		r.cache.LostDelete()
	} else {
		r.cache.Delete(c.Key, r.deletePos(c.Pos), now)
		r.cache.Applied(c.Pos)
	}
	r.markers.Applied(c.Key, c.Pos)
}

func (r *Region) deletePos(pos int64) int64 {
	if r.cfg.PlainDeletes {
		return 0
	}
	return pos
}

// Lookup decides how to answer a read of key for a user with this token,
// who has already waited for waited.
func (r *Region) Lookup(p Protection, key string, token int64, waited time.Duration, now time.Time) Decision {
	r.mu.Lock()
	defer r.mu.Unlock()
	if !p.Token {
		token = 0
	}
	if r.cfg.IsMain {
		// Mode main asks the database, not the cache in front of it: a commit
		// is there a moment before its delete has reached the entry.
		if p.AlwaysMain {
			return Decision{Action: ActLocal}
		}
	} else if p.AlwaysMain {
		return Decision{Action: ActMain, Why: WhyAlways}
	} else if r.tooOld(now) {
		return Decision{Action: ActMain, Why: WhyTooOld}
	}
	if e, ok := r.cache.Get(key, now); ok && e.AsOf >= token {
		return Decision{Action: ActCache, Entry: e}
	}
	// The main region's own copy has every commit, so it never goes further.
	if r.cfg.IsMain {
		return Decision{Action: ActLocal}
	}
	if p.Marker && r.markers.Has(key, now) {
		return Decision{Action: ActMain, Why: WhyMarker}
	}
	if token > r.copy.Pos() {
		// The write behind the token has committed, so it arrives within one
		// lag. Waiting is worth it only if that beats the trip.
		if r.stream.Age(now) <= r.cfg.RTT && waited < r.cfg.RTT {
			return Decision{Action: ActWait, Why: WhyToken}
		}
		return Decision{Action: ActMain, Why: WhyToken}
	}
	return Decision{Action: ActLocal}
}

func (r *Region) tooOld(now time.Time) bool {
	return r.cfg.StaleLimit > 0 && r.stream.Age(now) > r.cfg.StaleLimit
}

// ReadLocal reads the local database copy.
func (r *Region) ReadLocal(key string) (Row, int64) {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.copy.Read(key)
}

// Fill offers a row that was read at position asOf, here or in the main
// region, to the cache. The marker is asked as well as the cache: a cache
// node that restarted after a write from this region has forgotten the
// delete, and the stream has not repeated it yet.
func (r *Region) Fill(row Row, asOf int64, now time.Time) PutResult {
	r.mu.Lock()
	defer r.mu.Unlock()
	if asOf < r.markers.Want(row.Key) {
		return TooOld
	}
	return r.cache.Put(row, asOf, now)
}

// AddFromPeer offers an entry copied from another region's cache. The copy
// lives only for the rest of the entry's own TTL: with a new one, an old
// value could travel from cache to cache for ever. (Here all regions read one
// clock. Between machines, send the remaining time and not the end.)
func (r *Region) AddFromPeer(e Entry, now time.Time) PutResult {
	r.mu.Lock()
	defer r.mu.Unlock()
	if e.AsOf < r.markers.Want(e.Key) {
		return TooOld
	}
	res := r.cache.Add(e.Row, e.AsOf, now)
	if res == Stored {
		r.cache.EndBy(e.Key, e.ExpiresAt)
	}
	return res
}

// Peek returns the cached entry for key, for another region that warms its
// cache from this one, and for checks.
func (r *Region) Peek(key string, now time.Time) (Entry, bool) {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.cache.Get(key, now)
}

// StaleAnswer is the last resort when the main region is needed and cannot
// be reached: whatever the region has, unless the region is older than its
// staleness limit.
func (r *Region) StaleAnswer(key string, now time.Time) (Row, bool) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.tooOld(now) {
		return Row{}, false
	}
	row, _ := r.copy.Read(key)
	if e, ok := r.cache.Get(key, now); ok && e.Version > row.Version {
		row = e.Row
	}
	return row, row.Version > 0 // "not here" proves nothing about the main region
}

// WriteTicket is a write on its way to the main region.
type WriteTicket struct {
	key    string
	id     int64
	marked bool
}

// BeginWrite sets the marker, if the mode uses markers, before the write
// leaves the region.
func (r *Region) BeginWrite(p Protection, key string, now time.Time) WriteTicket {
	r.mu.Lock()
	defer r.mu.Unlock()
	t := WriteTicket{key: key}
	if p.Marker && !r.cfg.IsMain {
		t.id, t.marked = r.markers.Begin(key, now), true
	}
	return t
}

// AbortWrite takes the marker back when the write never reached the main
// region. When that is not known, call LoseAnswer instead.
func (r *Region) AbortWrite(t WriteTicket) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if t.marked {
		r.markers.Abort(t.key, t.id)
	}
}

// LoseAnswer handles a write that may have committed: the local entry goes,
// because a cached value would hide the marker, and the marker stays for
// MarkerTTL. The stream cannot end it earlier: nobody knows the position to
// wait for.
func (r *Region) LoseAnswer(t WriteTicket, now time.Time) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.cache.Delete(t.key, 0, now)
}

// FinishWrite handles the answer to a write that committed at pos: the
// marker now waits for pos, and the local cache entry goes.
func (r *Region) FinishWrite(t WriteTicket, pos int64, now time.Time) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if t.marked {
		r.markers.Commit(t.key, t.id, pos, r.copy.Pos())
	}
	r.cache.Delete(t.key, r.deletePos(pos), now)
}

// SetLag changes the replication lag.
func (r *Region) SetLag(lag time.Duration) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.stream.SetLag(lag)
}

// PauseStream stops the replication stream; ResumeStream starts it again.
func (r *Region) PauseStream() {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.stream.Pause()
}

// ResumeStream continues the stream from the last applied record.
func (r *Region) ResumeStream(now time.Time) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.stream.Resume(now)
}

// DropDeletes makes the stream's cache deletes get lost (rows still arrive)
// until it is called with false.
func (r *Region) DropDeletes(drop bool) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.dropDeletes = drop
}

// LoseMarkers empties the marker pool, as when its node dies.
func (r *Region) LoseMarkers() int {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.markers.Lose()
}

// Flush empties the cache. It is also the repair after lost deletes.
func (r *Region) Flush() int {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.cache.Flush(r.copy.Pos())
}

// Stats is a snapshot of a region for metrics, tests and the simulation.
type Stats struct {
	Pos         int64         // log position of the local database copy
	Backlog     int64         // records committed but not applied here
	Age         time.Duration // how far behind the region may be
	Entries     int
	Markers     int
	Applied     int64 // log records applied since the region started
	LostDeletes int64
}

// Stats returns the region's current numbers.
func (r *Region) Stats(now time.Time) Stats {
	r.mu.Lock()
	defer r.mu.Unlock()
	return Stats{Pos: r.stream.pos, Backlog: r.stream.Backlog(), Age: r.stream.Age(now), Entries: r.cache.Len(),
		Markers: r.markers.Len(), Applied: r.applied, LostDeletes: r.lostDeletes}
}

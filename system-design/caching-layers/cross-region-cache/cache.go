// One region's cache. Entries remember not only the row's version but also
// the log position of the database copy they were read from ("as of"), and
// deletes carry the position of the write that caused them. With those two
// numbers the cache can refuse a value that was read before a delete and
// arrives after it, and can tell a reader whether an entry is new enough.
//
// Author: Animesh Kumar Dubey

package crossregion

import "time"

// Entry is one cached row.
type Entry struct {
	Row
	AsOf      int64 // the copy it was read from had applied the log up to here
	ExpiresAt time.Time
}

// PutResult says what happened to a value offered to the cache.
type PutResult string

// The results of Put and Add.
const (
	Stored      PutResult = "stored"
	TooOld      PutResult = "too_old"       // read before a delete that the cache has already seen
	OlderCached PutResult = "newer_cached"  // the cache holds a newer version
	HeldOff     PutResult = "held_off"      // Add during a delete's hold-off time
	NotAdded    PutResult = "already_there" // Add on a key that is cached
)

// floor is the oldest position from which key may be filled.
type floor struct {
	pos int64
	at  time.Time
}

type floorRef struct {
	key string
	floor
}

// Cache is one region's cache. It has no lock of its own: Region guards it.
type Cache struct {
	ttl      time.Duration
	floorTTL time.Duration
	holdOff  time.Duration
	entries  map[string]Entry
	floors   map[string]floor
	order    []floorRef           // floors by age, to forget the oldest first
	holds    map[string]time.Time // key -> Add is refused until then
	minAsOf  int64                // no fill older than this, for any key
	applied  int64                // every delete up to here has been applied
	gap      bool                 // a delete was lost: applied may not move
}

// NewCache creates a cache whose entries live for ttl. Per-key floors are
// kept for floorTTL, which must be longer than the slowest fill. A holdOff
// above 0 makes every delete refuse Add on its key for that long. applied is
// the position of the snapshot the region starts from: there are no floors for
// the deletes before it, so nothing read before it may be stored.
func NewCache(ttl, floorTTL, holdOff time.Duration, applied int64) *Cache {
	return &Cache{ttl: ttl, floorTTL: floorTTL, holdOff: holdOff, entries: map[string]Entry{}, floors: map[string]floor{},
		holds: map[string]time.Time{}, minAsOf: applied, applied: applied}
}

// Get returns the entry for key if it is cached and not expired. Its AsOf
// is raised to the last delete the cache has applied: an entry that
// survived every delete up to there is as good as one read there.
func (c *Cache) Get(key string, now time.Time) (Entry, bool) {
	e, ok := c.entries[key]
	if !ok || !now.Before(e.ExpiresAt) {
		delete(c.entries, key)
		return Entry{}, false
	}
	e.AsOf = max(e.AsOf, c.applied)
	return e, true
}

// Put stores a row read from a database copy that had applied the log up
// to asOf, unless the cache already knows of something newer.
func (c *Cache) Put(row Row, asOf int64, now time.Time) PutResult {
	if asOf < c.minAsOf || asOf < c.floors[row.Key].pos {
		return TooOld
	}
	if cur, ok := c.entries[row.Key]; ok && cur.Version > row.Version && now.Before(cur.ExpiresAt) {
		return OlderCached
	}
	c.entries[row.Key] = Entry{Row: row, AsOf: asOf, ExpiresAt: now.Add(c.ttl)}
	return Stored
}

// Add stores a row copied from another cache. It never replaces an entry,
// and a recent delete refuses it for the hold-off time.
func (c *Cache) Add(row Row, asOf int64, now time.Time) PutResult {
	if now.Before(c.holds[row.Key]) {
		return HeldOff
	}
	if _, ok := c.Get(row.Key, now); ok {
		return NotAdded
	}
	return c.Put(row, asOf, now)
}

// EndBy makes the entry of key expire at t if it would live longer.
func (c *Cache) EndBy(key string, t time.Time) {
	if e, ok := c.entries[key]; ok && t.Before(e.ExpiresAt) {
		e.ExpiresAt = t
		c.entries[key] = e
	}
}

// Delete removes key because of the write at pos. An entry read at pos or
// later already contains that write and stays. A pos of 0 is a delete
// without a version, as a plain cache has: it removes whatever is there
// and leaves nothing behind that could refuse an old value later.
func (c *Cache) Delete(key string, pos int64, now time.Time) {
	c.forgetOldFloors(now)
	if c.holdOff > 0 {
		c.holds[key] = now.Add(c.holdOff)
	}
	if e, ok := c.entries[key]; ok && (pos == 0 || e.AsOf < pos) {
		delete(c.entries, key)
	}
	if pos > 0 && pos >= c.floors[key].pos {
		f := floor{pos: pos, at: now}
		c.floors[key] = f
		c.order = append(c.order, floorRef{key: key, floor: f})
	}
}

// Applied records that every delete up to pos has reached the cache. After
// a lost delete the claim would be false, so the position stays where it
// was until Flush.
func (c *Cache) Applied(pos int64) {
	if !c.gap {
		c.applied = max(c.applied, pos)
	}
}

// LostDelete records that a delete did not reach the cache.
func (c *Cache) LostDelete() { c.gap = true }

// Flush empties the cache, as a restarted node or an operator would. The
// per-key floors are lost too, so one floor for every key takes their
// place: nothing read before pos may be stored.
func (c *Cache) Flush(pos int64) int {
	n := len(c.entries)
	clear(c.entries)
	clear(c.floors)
	clear(c.holds)
	c.order, c.gap = nil, false
	c.minAsOf, c.applied = max(c.minAsOf, pos), max(c.applied, pos)
	return n
}

// Len returns the number of entries, expired ones included.
func (c *Cache) Len() int { return len(c.entries) }

// forgetOldFloors drops floors older than floorTTL so that they do not pile
// up. What they knew is folded into minAsOf, but only as far as the cache
// has applied the stream: a higher bound would refuse every local fill.
func (c *Cache) forgetOldFloors(now time.Time) {
	n := 0
	for n < len(c.order) && now.Sub(c.order[n].at) >= c.floorTTL {
		old := c.order[n]
		if c.floors[old.key] == old.floor {
			delete(c.floors, old.key)
			delete(c.holds, old.key)
		}
		c.minAsOf = max(c.minAsOf, min(old.pos, c.applied))
		n++
	}
	c.order = c.order[n:]
}

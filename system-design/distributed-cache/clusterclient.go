// Client for the cluster mode: it routes with the coordinator's map,
// refreshes the map periodically and whenever a node says it is out of
// date, reads from the primary and fails over to replicas, writes to the
// primary only, and falls back to invalidating every owner directly when
// the primary cannot take a delete.
//
// Author: Animesh Kumar Dubey

package dcache

import (
	"errors"
	"fmt"
	"net/http"
	"sort"
	"sync"
	"time"
)

// ClusterNodeAPI is what a ClusterClient needs from one node. *Node and
// *HTTPNode implement it.
type ClusterNodeAPI interface {
	Get(key string, ifVersion uint64) (GetResult, error)
	ClusterSet(key, value string, version uint64, ttl time.Duration, epoch uint64) error
	ClusterDelete(key string, version uint64, epoch uint64) error
	Replicator
}

// Cache is what CacheAside needs from a cache client. Both Client and
// ClusterClient implement it.
type Cache interface {
	Get(key string) (string, bool, error)
	SetAt(key, value string, version uint64, ttl time.Duration) error
	DeleteAt(key string, version uint64) error
}

// ClusterClientConfig configures a ClusterClient.
type ClusterClientConfig struct {
	// MapSource returns the current cluster map: the coordinator in
	// process, or MapFrom, which asks the nodes over HTTP. Required.
	MapSource func() (ClusterMap, error)
	// Nodes reaches members in process. Members not listed are reached
	// over HTTP at the address in the map.
	Nodes map[string]ClusterNodeAPI
	// HTTPClient is used to reach members over HTTP (default: 2 s
	// timeout). Until a crashed node is removed, a read that goes to it
	// first waits this long before it fails over.
	HTTPClient *http.Client
	// RefreshEvery is how often the client re-reads the map on its own
	// (default 1 s). Errors that mean "your map is old" force a refresh at
	// once, so this mainly bounds how long reads keep going to a member
	// that was removed.
	RefreshEvery time.Duration
	// Versions issues versions for Set and Delete (SetAt and DeleteAt
	// take the caller's, typically the database row version). Set and
	// Delete fail without it.
	Versions interface{ Next() uint64 }
	Clock    Clock
}

// ClusterClientStats counts what a ClusterClient did.
type ClusterClientStats struct {
	Gets      int `json:"gets"`
	Hits      int `json:"hits"`
	Misses    int `json:"misses"`
	Failovers int `json:"failovers"`
	// ReadErrors counts reads no owner could answer.
	ReadErrors int `json:"read_errors"`
	Writes     int `json:"writes"`
	// WriteErrors counts writes that failed after the retry.
	WriteErrors int `json:"write_errors"`
	// Refreshes counts maps installed; Retries writes re-sent after a
	// refresh forced by a stale-map error.
	Refreshes int `json:"refreshes"`
	Retries   int `json:"retries"`
	// FallbackInvalidations counts deletes sent straight to the owners
	// because the primary could not take them.
	FallbackInvalidations int `json:"fallback_invalidations"`
	// FallbackFills counts sets written to a replica because the primary
	// did not answer.
	FallbackFills int `json:"fallback_fills"`
	// MissedInvalidations is how many keys must still be invalidated on an
	// owner that did not answer when they were deleted or written.
	MissedInvalidations int `json:"missed_invalidations"`
}

// maxMissed bounds how many missed invalidations a client remembers.
const maxMissed = 10_000

// ClusterClient is the client of the cluster mode. Safe for concurrent use.
type ClusterClient struct {
	cfg ClusterClientConfig

	mu          sync.Mutex
	route       *routing
	lastRefresh time.Time
	httpNodes   map[string]*HTTPNode
	stats       ClusterClientStats
	// missed holds, per node and key, the version of a write the node did
	// not take. The client delivers it as a delete before it uses the node
	// again, so it never reads a value there that it had replaced.
	missed map[string]map[string]uint64
}

// NewClusterClient loads the first map and returns the client.
func NewClusterClient(cfg ClusterClientConfig) (*ClusterClient, error) {
	if cfg.MapSource == nil {
		return nil, errors.New("dcache: ClusterClientConfig.MapSource is required")
	}
	if cfg.RefreshEvery <= 0 {
		cfg.RefreshEvery = time.Second
	}
	if cfg.Clock == nil {
		cfg.Clock = SystemClock{}
	}
	c := &ClusterClient{cfg: cfg, httpNodes: map[string]*HTTPNode{}}
	if err := c.Refresh(); err != nil {
		return nil, err
	}
	return c, nil
}

// Refresh re-reads the map now and installs it if it is newer.
func (c *ClusterClient) Refresh() error {
	m, err := c.cfg.MapSource()
	c.mu.Lock()
	defer c.mu.Unlock()
	c.lastRefresh = c.cfg.Clock.Now()
	if err != nil {
		if c.route == nil {
			return fmt.Errorf("dcache: no cluster map: %w", err)
		}
		return nil // keep routing with the map we have
	}
	if c.route == nil || m.Epoch > c.route.m.Epoch {
		for name := range c.missed {
			// A node that was removed, or removed and added again, has
			// emptied itself: there is nothing left to invalidate.
			if joined, ok := m.Joined[name]; !ok || joined > c.route.m.Epoch {
				c.stats.MissedInvalidations -= len(c.missed[name])
				delete(c.missed, name)
			}
		}
		c.route = newRouting(m)
		c.stats.Refreshes++
	}
	return nil
}

// remember notes that the node name did not take the write of key at
// version. It returns false when the client already remembers too many.
func (c *ClusterClient) remember(name, key string, version uint64) bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	old, had := c.missed[name][key]
	if !had {
		if c.stats.MissedInvalidations >= maxMissed {
			return false
		}
		c.stats.MissedInvalidations++
	}
	if c.missed == nil {
		c.missed = map[string]map[string]uint64{}
	}
	if c.missed[name] == nil {
		c.missed[name] = map[string]uint64{}
	}
	c.missed[name][key] = max(old, version)
	return true
}

// deliverMissed has the node name forget what it missed newer writes of.
func (c *ClusterClient) deliverMissed(n Replicator, name string, epoch uint64) error {
	c.mu.Lock()
	var ops []ReplOp
	for key, version := range c.missed[name] {
		ops = append(ops, ReplOp{Key: key, Entry: c.tombstone(version)})
	}
	c.mu.Unlock()
	sort.Slice(ops, func(i, j int) bool { return ops[i].Key < ops[j].Key })
	for len(ops) > 0 {
		k := firstBatch(ops)
		if err := n.Replicate(epoch, ops[:k]); err != nil && !IsRefusal(err) {
			return err
		}
		c.mu.Lock()
		for _, op := range ops[:k] {
			// Keep it if a newer delete was missed meanwhile.
			if v, ok := c.missed[name][op.Key]; ok && v <= op.Entry.Version {
				delete(c.missed[name], op.Key)
				c.stats.MissedInvalidations--
			}
		}
		c.mu.Unlock()
		ops = ops[k:]
	}
	return nil
}

func (c *ClusterClient) tombstone(version uint64) Entry {
	return Entry{Version: version, Deleted: true, ExpiresAt: c.cfg.Clock.Now().Add(DefaultTombstoneTTL)}
}

func (c *ClusterClient) current() *routing {
	c.mu.Lock()
	due := c.cfg.Clock.Now().Sub(c.lastRefresh) >= c.cfg.RefreshEvery
	c.mu.Unlock()
	if due {
		_ = c.Refresh()
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.route
}

// Map returns the map the client routes with.
func (c *ClusterClient) Map() ClusterMap { return c.current().m }

// Owners returns the owners of key in the client's map, primary first.
func (c *ClusterClient) Owners(key string) []string { return c.current().owners(key) }

// Stats returns a snapshot of the counters.
func (c *ClusterClient) Stats() ClusterClientStats {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.stats
}

func (c *ClusterClient) count(f func(*ClusterClientStats)) {
	c.mu.Lock()
	f(&c.stats)
	c.mu.Unlock()
}

// AddNode tells the client how to reach a member in process (a node that
// joined after the client was built).
func (c *ClusterClient) AddNode(name string, n ClusterNodeAPI) {
	c.mu.Lock()
	defer c.mu.Unlock()
	nodes := map[string]ClusterNodeAPI{name: n}
	for k, v := range c.cfg.Nodes {
		if k != name {
			nodes[k] = v
		}
	}
	c.cfg.Nodes = nodes
}

func (c *ClusterClient) node(r *routing, name string) ClusterNodeAPI {
	c.mu.Lock()
	defer c.mu.Unlock()
	if n, ok := c.cfg.Nodes[name]; ok {
		return n
	}
	if r.m.Addrs[name] == "" {
		return nil
	}
	return httpNodeAt(c.httpNodes, name, r.m.Addrs[name], c.cfg.HTTPClient)
}

// read asks one owner for key, after delivering what it missed.
func (c *ClusterClient) read(n ClusterNodeAPI, name, key string, epoch uint64) (GetResult, error) {
	if err := c.deliverMissed(n, name, epoch); err != nil {
		if staleMap(err) {
			_ = c.Refresh() // the next read can use this node again
		}
		return GetResult{}, err
	}
	return n.Get(key, 0)
}

// Get reads key from its primary, failing over to the next owner when a
// node does not answer. A read from a replica can be stale under async
// replication: that is the price of reading while the primary is down.
// Reads are not fenced: a node that was replaced but does not know it yet
// answers whoever still routes to it.
func (c *ClusterClient) Get(key string) (string, bool, error) {
	c.count(func(s *ClusterClientStats) { s.Gets++ })
	r := c.current()
	for _, name := range r.owners(key) {
		n := c.node(r, name)
		if n == nil {
			continue
		}
		res, err := c.read(n, name, key, r.m.Epoch)
		if err != nil {
			c.count(func(s *ClusterClientStats) { s.Failovers++ })
			continue
		}
		if res.Status == Miss {
			c.count(func(s *ClusterClientStats) { s.Misses++ })
			return "", false, nil
		}
		c.count(func(s *ClusterClientStats) { s.Hits++ })
		return res.Value, true, nil
	}
	c.count(func(s *ClusterClientStats) { s.ReadErrors++ })
	return "", false, fmt.Errorf("get %q: %w", key, ErrAllReplicasDown)
}

// GetEntry is Get that also returns the version it read (0 on a miss).
// The simulation uses it to detect stale reads.
func (c *ClusterClient) GetEntry(key string) (GetResult, error) {
	r := c.current()
	for _, name := range r.owners(key) {
		n := c.node(r, name)
		if n == nil {
			continue
		}
		res, err := c.read(n, name, key, r.m.Epoch)
		if err != nil {
			c.count(func(s *ClusterClientStats) { s.Failovers++ })
			continue
		}
		c.count(func(s *ClusterClientStats) {
			s.Gets++
			if res.Status == Miss {
				s.Misses++
			} else {
				s.Hits++
			}
		})
		return res, nil
	}
	c.count(func(s *ClusterClientStats) { s.Gets++; s.ReadErrors++ })
	return GetResult{}, fmt.Errorf("get %q: %w", key, ErrAllReplicasDown)
}

// staleMap reports errors that mean "refresh your map and try again".
func staleMap(err error) bool {
	return errors.Is(err, ErrStaleEpoch) || errors.Is(err, ErrNotPrimary) ||
		errors.Is(err, ErrLeaseExpired) || errors.Is(err, ErrFenced)
}

// toPrimary sends a write to the key's primary, refreshing the map and
// retrying once if the node says the client's map is out of date.
func (c *ClusterClient) toPrimary(key string, write func(ClusterNodeAPI, uint64) error) error {
	c.count(func(s *ClusterClientStats) { s.Writes++ })
	var err error
	for attempt := 0; attempt < 2; attempt++ {
		if attempt > 0 {
			_ = c.Refresh()
			c.count(func(s *ClusterClientStats) { s.Retries++ })
		}
		r := c.current()
		owners := r.owners(key)
		if len(owners) == 0 {
			return fmt.Errorf("write %q: %w", key, ErrAllReplicasDown)
		}
		n := c.node(r, owners[0])
		if n == nil {
			err = fmt.Errorf("%w: no route to %s", ErrNodeDown, owners[0])
		} else if err = c.deliverMissed(n, owners[0], r.m.Epoch); err == nil {
			err = write(n, r.m.Epoch)
		}
		if err == nil || !staleMap(err) {
			break
		}
	}
	if err != nil {
		c.count(func(s *ClusterClientStats) { s.WriteErrors++ })
	}
	return err
}

// SetAt writes value at the caller's version through the primary.
//
// If the primary does not answer, the value is written straight to the
// other owners instead (a fallback fill). Without it, a hot key that was
// invalidated while its primary is down cannot be cached again until the
// failure detector removes the primary: every read of it fails over to
// the replica, misses, and goes to the database. The fill is versioned,
// so putting it on a replica can never overwrite anything newer. An owner
// that did not get it may hold an older value, so the client treats it like
// one that missed a delete (see DeleteAt).
func (c *ClusterClient) SetAt(key, value string, version uint64, ttl time.Duration) error {
	err := c.toPrimary(key, func(n ClusterNodeAPI, epoch uint64) error {
		return n.ClusterSet(key, value, version, ttl, epoch)
	})
	if err == nil || !errors.Is(err, ErrNodeDown) || ttl < 0 {
		return err
	}
	r := c.current()
	e := Entry{Value: value, Version: version}
	if ttl > 0 {
		e.ExpiresAt = c.cfg.Clock.Now().Add(ttl)
	}
	op := []ReplOp{{Key: key, Entry: e}}
	reached, forgotten := 0, 0
	for i, name := range r.owners(key) {
		if n := c.node(r, name); i > 0 && n != nil && n.Replicate(r.m.Epoch, op) == nil {
			reached++
		} else if !c.remember(name, key, version) {
			forgotten++
		}
	}
	if reached == 0 || forgotten > 0 {
		return err
	}
	c.count(func(s *ClusterClientStats) { s.FallbackFills++ })
	return nil
}

var errNoVersions = errors.New("dcache: Set and Delete need ClusterClientConfig.Versions")

// Set writes value with a version from ClusterClientConfig.Versions.
func (c *ClusterClient) Set(key, value string, ttl time.Duration) error {
	if c.cfg.Versions == nil {
		return errNoVersions
	}
	return c.SetAt(key, value, c.cfg.Versions.Next(), ttl)
}

// DeleteAt invalidates key at the caller's version. If the primary cannot
// take the delete (down, or a synchronous replica missing), the tombstone
// is sent straight to every owner that answers: deletes are versioned, so
// applying one anywhere is always safe, while a missed invalidation would
// leave an old value to be served when a replica is promoted.
//
// It succeeds when one owner took the tombstone. The client remembers the
// owners that did not, and delivers it before it uses them again. Other
// clients can read the old value from such an owner until then, and until
// the value's TTL if this client is gone by that time.
func (c *ClusterClient) DeleteAt(key string, version uint64) error {
	err := c.toPrimary(key, func(n ClusterNodeAPI, epoch uint64) error {
		return n.ClusterDelete(key, version, epoch)
	})
	if err == nil {
		return nil
	}
	c.count(func(s *ClusterClientStats) { s.FallbackInvalidations++ })
	r := c.current()
	op := []ReplOp{{Key: key, Entry: c.tombstone(version)}}
	reached, forgotten := 0, 0
	for i, name := range r.owners(key) {
		// If the primary just failed to answer, do not wait for it twice.
		skip := i == 0 && errors.Is(err, ErrNodeDown)
		if n := c.node(r, name); !skip && n != nil && n.Replicate(r.m.Epoch, op) == nil {
			reached++
		} else if !c.remember(name, key, version) {
			forgotten++
		}
	}
	if reached == 0 || forgotten > 0 {
		return err
	}
	return nil
}

// Delete invalidates key with a version from ClusterClientConfig.Versions.
func (c *ClusterClient) Delete(key string) error {
	if c.cfg.Versions == nil {
		return errNoVersions
	}
	return c.DeleteAt(key, c.cfg.Versions.Next())
}

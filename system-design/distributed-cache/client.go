// Distributed cache client that shards keys over a hash ring, replicates
// writes, fails reads over to replicas and optionally uses a near cache.
//
// Author: Animesh Kumar Dubey

package dcache

import (
	"errors"
	"fmt"
	"sort"
	"sync"
	"time"
)

// ErrAllReplicasDown is returned when no replica of a key answered. (If one
// answered and refused the write, the client returns that error.)
var ErrAllReplicasDown = errors.New("dcache: every replica of the key is down")

// Config configures a Client.
type Config struct {
	// Nodes maps node names to how to reach them. Required.
	Nodes map[string]NodeAPI
	// Replication is how many nodes hold each key (default 2).
	Replication int
	// VNodes is the number of virtual nodes per node on the ring
	// (default 160).
	VNodes int
	// Versions issues write versions. Required: all clients of a cluster
	// must share a source whose numbers only go up (see Counter).
	Versions interface{ Next() uint64 }
	// Clock drives the near cache (default SystemClock).
	Clock Clock
	// Near enables the near cache when non-nil.
	Near *NearConfig
}

// ClientStats counts what one client did.
type ClientStats struct {
	Gets int `json:"gets"`
	// Hits and Misses are answers from the cluster (not the near cache).
	Hits   int `json:"hits"`
	Misses int `json:"misses"`
	// NearHits were served from the near cache without a network call.
	NearHits int `json:"near_hits"`
	// Revalidations asked the cluster "is version V still current?";
	// NotModified counts the ones answered yes (no value transferred).
	Revalidations int `json:"revalidations"`
	NotModified   int `json:"not_modified"`
	// Failovers counts replicas skipped because they were down.
	Failovers int `json:"failovers"`
	// Errors counts operations that failed on every replica.
	Errors int `json:"errors"`
	// Writes counts Set and Delete calls; PartialWrites those that
	// reached some but not all replicas.
	Writes        int `json:"writes"`
	PartialWrites int `json:"partial_writes"`
}

// Client is the cache client: it shards keys over the nodes with
// consistent hashing, writes each key to Replication nodes, reads from the
// first replica that answers, and optionally keeps hot keys locally.
//
// Writes go to every replica and succeed if at least one stored them (or
// already had something newer). Reads go to the primary and fail over to
// the next replica only if the primary is down, not if it misses: asking
// every replica on a miss would double the cost of every miss. The cost of
// that choice is that a primary which restarted empty reports misses
// until the data is written again, which in cache-aside means one reload
// from the database, the normal miss path.
//
// Client is safe for concurrent use.
type Client struct {
	nodes    map[string]NodeAPI
	ring     *ring
	rf       int
	versions interface{ Next() uint64 }
	clock    Clock
	near     *NearCache

	mu    sync.Mutex
	stats ClientStats
}

// NewClient validates cfg and builds a client.
func NewClient(cfg Config) (*Client, error) {
	if len(cfg.Nodes) == 0 {
		return nil, errors.New("dcache: Config.Nodes is empty")
	}
	if cfg.Versions == nil {
		return nil, errors.New("dcache: Config.Versions is required")
	}
	if cfg.Replication < 1 {
		cfg.Replication = 2
	}
	if cfg.VNodes < 1 {
		cfg.VNodes = 160
	}
	if cfg.Clock == nil {
		cfg.Clock = SystemClock{}
	}
	names := make([]string, 0, len(cfg.Nodes))
	for n := range cfg.Nodes {
		names = append(names, n)
	}
	sort.Strings(names)
	c := &Client{nodes: cfg.Nodes, ring: newRing(cfg.VNodes, names), rf: cfg.Replication,
		versions: cfg.Versions, clock: cfg.Clock}
	if cfg.Near != nil {
		c.near = newNearCache(*cfg.Near, cfg.Clock)
	}
	return c, nil
}

// Owners returns the replicas of key, primary first.
func (c *Client) Owners(key string) []string { return c.ring.replicas(key, c.rf) }

// Near returns the client's near cache (nil when disabled).
func (c *Client) Near() *NearCache { return c.near }

// Stats returns a snapshot of the client's counters.
func (c *Client) Stats() ClientStats {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.stats
}

func (c *Client) count(f func(*ClientStats)) {
	c.mu.Lock()
	defer c.mu.Unlock()
	f(&c.stats)
}

// Get returns the cached value of key, whether it was found, and an error
// only when no replica could be asked.
func (c *Client) Get(key string) (string, bool, error) {
	c.count(func(s *ClientStats) { s.Gets++ })
	var local nearEntry
	var haveLocal bool
	var gen uint64
	if c.near != nil {
		gen = c.near.generation(key)
		var fresh bool
		local, fresh, haveLocal = c.near.lookup(key)
		if haveLocal && fresh {
			c.count(func(s *ClientStats) { s.NearHits++ })
			return local.value, true, nil
		}
	}
	ifVersion := uint64(0)
	if haveLocal {
		ifVersion = local.version
		c.count(func(s *ClientStats) { s.Revalidations++ })
	}
	for _, name := range c.Owners(key) {
		res, err := c.nodes[name].Get(key, ifVersion)
		if err != nil {
			c.count(func(s *ClientStats) { s.Failovers++ })
			continue
		}
		switch res.Status {
		case NotModified:
			c.near.revalidated(key, local.version)
			c.count(func(s *ClientStats) { s.NotModified++ })
			return local.value, true, nil
		case Miss:
			if c.near != nil {
				// The key is gone (deleted or expired) on the cluster:
				// the local copy must go too, or it would outlive it.
				c.near.remove(key)
				c.near.recordRead(key)
			}
			c.count(func(s *ClientStats) { s.Misses++ })
			return "", false, nil
		default:
			if c.near != nil && (haveLocal || c.near.recordRead(key)) {
				c.near.put(key, res.Value, res.Version, gen)
			}
			c.count(func(s *ClientStats) { s.Hits++ })
			return res.Value, true, nil
		}
	}
	c.count(func(s *ClientStats) { s.Errors++ })
	return "", false, fmt.Errorf("get %q: %w", key, ErrAllReplicasDown)
}

// Set writes value to every replica of key with a fresh version from
// Config.Versions.
func (c *Client) Set(key, value string, ttl time.Duration) error {
	return c.SetAt(key, value, c.versions.Next(), ttl)
}

// SetAt writes value with a version chosen by the caller, typically the
// version of the database row it was loaded from. Do not mix SetAt and
// Set on the same keys: the two version sources are not comparable.
func (c *Client) SetAt(key, value string, version uint64, ttl time.Duration) error {
	return c.writeAll(key, func(n NodeAPI) (bool, error) { return n.Set(key, value, version, ttl) })
}

// Delete removes key from every replica (as a versioned tombstone).
func (c *Client) Delete(key string) error {
	return c.DeleteAt(key, c.versions.Next())
}

// DeleteAt deletes key with a version chosen by the caller (see SetAt).
func (c *Client) DeleteAt(key string, version uint64) error {
	return c.writeAll(key, func(n NodeAPI) (bool, error) { return n.Delete(key, version) })
}

func (c *Client) writeAll(key string, write func(NodeAPI) (bool, error)) error {
	if c.near != nil {
		// Drop the local copy before writing: if the write fails half way
		// we would rather re-read than keep serving the old value. And
		// again after it, for a read that fetched the old value meanwhile.
		c.near.wrote(key)
		defer c.near.wrote(key)
	}
	owners := c.Owners(key)
	ok := 0
	var refused error
	for _, name := range owners {
		// A stale-version answer (applied == false) still counts: the
		// replica already holds something newer than this write.
		if _, err := write(c.nodes[name]); err == nil {
			ok++
		} else if errors.Is(err, ErrNodeDown) {
			c.count(func(s *ClientStats) { s.Failovers++ })
		} else {
			refused = err // the node is up and said no (too large, say)
		}
	}
	c.count(func(s *ClientStats) {
		s.Writes++
		if ok > 0 && ok < len(owners) {
			s.PartialWrites++
		}
		if ok == 0 {
			s.Errors++
		}
	})
	switch {
	case ok > 0:
		return nil
	case refused != nil:
		return fmt.Errorf("write %q: %w", key, refused)
	}
	return fmt.Errorf("write %q: %w", key, ErrAllReplicasDown)
}

// An in-memory key-value cluster placed by a versioned Membership, used to
// show what consistent hashing has to do under live traffic: stream data to
// a joining node before it takes reads, hand data over when a node leaves,
// survive a crash with replicas, and catch clients that route with an old
// ring version (redirect on mismatch).
//
// Author: Animesh Kumar Dubey

package chash

import (
	"errors"
	"fmt"
	"sort"
	"sync"
)

// ErrNodeDown is returned by a node whose process is not running. A real
// client sees a refused connection or a timeout.
var ErrNodeDown = errors.New("chash: node is down")

// ErrNoOwnerAnswered is returned when every owner of a key failed.
var ErrNoOwnerAnswered = errors.New("chash: no owner of the key answered")

// WrongOwnerError is a node's answer to a request it should not serve: the
// node does not own the key (any more, or not yet), or the request is a
// write routed with an older ring version, whose owner list may have
// changed. It carries the current version and owners, so
// the client can refresh its view and retry: the same idea as Redis
// Cluster's MOVED reply, Kafka's NOT_LEADER_FOR_PARTITION and HTTP 421
// Misdirected Request.
type WrongOwnerError struct {
	Node    string
	Version uint64
	Owners  []string
}

func (e *WrongOwnerError) Error() string {
	return fmt.Sprintf("chash: %s does not own the key at ring version %d (owners %v)", e.Node, e.Version, e.Owners)
}

// Item is a stored value. Seq orders writes (last writer wins): a write,
// a streamed copy or a retry only replaces an item with a smaller Seq, so
// copying data while new writes arrive can never bring back an old value.
type Item struct {
	Value string `json:"value"`
	Seq   uint64 `json:"seq"`
}

// ClusterStats counts what the cluster did.
type ClusterStats struct {
	Redirects int `json:"redirects"` // WrongOwnerError answers
	Streamed  int `json:"streamed"`  // copies made by Stream
	Cleaned   int `json:"cleaned"`   // copies dropped by Cleanup
}

// Cluster is a set of in-memory storage nodes placed by a Membership with
// replication factor RF. Storage nodes keep their data while they are
// members; a node that is killed keeps its data on "disk" but answers
// nothing until it is revived.
//
// CheckVersion turns on the ring-version check. With it, every request
// carries the version the client routed with. A node serves a read only if
// it is a read owner of the key now, and a write only if it is a write owner
// and the client's version is current; otherwise it answers WrongOwnerError,
// so the client refreshes its view and retries. Without it, a node serves
// whatever it is sent, which lets a client with an old view write to a node
// nobody reads from any more (the anomaly the tests demonstrate).
//
// Cluster is safe for concurrent use.
type Cluster struct {
	m            *Membership
	rf           int
	CheckVersion bool

	mu    sync.Mutex
	data  map[string]map[string]Item // node -> key -> item
	down  map[string]bool
	seq   uint64
	stats ClusterStats
}

// NewCluster creates a cluster over m with replication factor rf.
func NewCluster(m *Membership, rf int, checkVersion bool) *Cluster {
	return &Cluster{m: m, rf: max(rf, 1), CheckVersion: checkVersion,
		data: map[string]map[string]Item{}, down: map[string]bool{}}
}

// Membership returns the cluster's membership.
func (c *Cluster) Membership() *Membership { return c.m }

// RF returns the replication factor.
func (c *Cluster) RF() int { return c.rf }

// NextSeq hands out the next write sequence number (a stand-in for a
// hybrid logical clock or a per-key version assigned by the coordinator).
func (c *Cluster) NextSeq() uint64 {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.seq++
	return c.seq
}

// Kill stops node's process: it keeps its data but answers ErrNodeDown.
// Membership is not changed; that is the failure detector's job (Remove).
func (c *Cluster) Kill(node string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.down[node] = true
}

// Revive restarts a killed node.
func (c *Cluster) Revive(node string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	delete(c.down, node)
}

// check is the version check every request goes through.
func (c *Cluster) check(node string, clientVersion uint64, key string, write bool) error {
	if c.down[node] {
		return ErrNodeDown
	}
	if !c.CheckVersion {
		return nil
	}
	view := c.m.View()
	// A read routed with an old view is still correct if this node is a
	// read owner now: every current write reaches it. A write is not: the
	// client computed its owner list from the old view, so even if this
	// node is on both lists, the client may be skipping a node that joined
	// since (the copy streamed to it would stay stale). Writes therefore
	// need the current version, the same fencing a leader epoch gives.
	//
	// The version alone is not enough: a client with the current version
	// can still send a key to the wrong node (a bug, a mixed-up address),
	// and a write accepted there is a write nobody will ever read.
	if (!write || clientVersion == view.Version) && view.Owns(node, key, c.rf, write) {
		return nil
	}
	c.stats.Redirects++
	owners, _ := view.ReadOwners(key, c.rf)
	if write {
		owners, _ = view.WriteOwners(key, c.rf)
	}
	return &WrongOwnerError{Node: node, Version: view.Version, Owners: owners}
}

// ServePut is what node does with a write routed by a client at
// clientVersion.
func (c *Cluster) ServePut(node string, clientVersion uint64, key string, it Item) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	if err := c.check(node, clientVersion, key, true); err != nil {
		return err
	}
	c.store(node, key, it)
	return nil
}

// ServeGet is what node does with a read routed by a client at
// clientVersion. found is false if the node has no copy.
func (c *Cluster) ServeGet(node string, clientVersion uint64, key string) (Item, bool, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if err := c.check(node, clientVersion, key, false); err != nil {
		return Item{}, false, err
	}
	it, ok := c.data[node][key]
	return it, ok, nil
}

// store keeps it unless node already has a newer version. Callers hold mu.
func (c *Cluster) store(node, key string, it Item) bool {
	m := c.data[node]
	if m == nil {
		m = map[string]Item{}
		c.data[node] = m
	}
	if old, ok := m[key]; ok && old.Seq >= it.Seq {
		return false
	}
	m[key] = it
	return true
}

// Stream copies every key to each of its write owners that lacks it (or
// holds an older version), from any live node that has it. Run it after
// BeginJoin (to fill the joining node), after BeginLeave (to fill the
// nodes taking over) and after Remove (to re-replicate the keys that lost
// a copy). It returns the number of copies made.
//
// Real systems stream whole ranges as files (Cassandra), or move one
// partition at a time (Kafka, CockroachDB); copying key by key is the
// same idea at teaching scale.
func (c *Cluster) Stream() int {
	c.mu.Lock()
	defer c.mu.Unlock()
	view := c.m.View() // under the lock, see Cleanup
	latest := c.latestLocked()
	copies := 0
	for _, key := range sortedKeys(latest) {
		owners, err := view.WriteOwners(key, c.rf)
		if err != nil {
			continue
		}
		for _, o := range owners {
			if !c.down[o] && c.store(o, key, latest[key]) {
				copies++
			}
		}
	}
	c.stats.Streamed += copies
	return copies
}

// Cleanup drops copies held by nodes that are no longer write owners of
// the key (Cassandra's nodetool cleanup), and forgets nodes that have left.
// Until it runs, an old owner still holds a stale copy, which is harmless
// as long as nobody reads it: the version check makes sure of that. Run it
// only after Stream, or it drops copies the new owner does not have yet.
//
// The view is read while the lock is held. Read before it, a node could
// start joining and receive copies while Cleanup waits for the lock, and
// Cleanup would delete them as belonging to a stranger.
func (c *Cluster) Cleanup() int {
	c.mu.Lock()
	defer c.mu.Unlock()
	view := c.m.View()
	dropped := 0
	for node, keys := range c.data {
		for key := range keys {
			if _, member := view.State(node); !member || !view.Owns(node, key, c.rf, true) {
				delete(keys, key)
				dropped++
			}
		}
	}
	c.stats.Cleaned += dropped
	return dropped
}

// latestLocked returns the newest copy of every key held by a live node.
func (c *Cluster) latestLocked() map[string]Item {
	latest := map[string]Item{}
	for node, keys := range c.data {
		if c.down[node] {
			continue
		}
		for k, it := range keys {
			if old, ok := latest[k]; !ok || it.Seq > old.Seq {
				latest[k] = it
			}
		}
	}
	return latest
}

// Holds returns node's copy of key (for tests and reports).
func (c *Cluster) Holds(node, key string) (Item, bool) {
	c.mu.Lock()
	defer c.mu.Unlock()
	it, ok := c.data[node][key]
	return it, ok
}

// Copies counts the live members holding the newest version of key.
func (c *Cluster) Copies(key string) int {
	c.mu.Lock()
	defer c.mu.Unlock()
	view := c.m.View()
	newest := c.latestLocked()[key]
	n := 0
	for node, keys := range c.data {
		if _, member := view.State(node); member && !c.down[node] {
			if it, ok := keys[key]; ok && it.Seq == newest.Seq {
				n++
			}
		}
	}
	return n
}

// Stats returns a copy of the counters.
func (c *Cluster) Stats() ClusterStats {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.stats
}

func sortedKeys(m map[string]Item) []string {
	out := make([]string, 0, len(m))
	for k := range m {
		out = append(out, k)
	}
	sort.Strings(out)
	return out
}

// Client routes requests with a cached View, as a smart client library
// (or a proxy) does. It refreshes the view only when a node tells it that
// it is out of date, so a stable cluster costs no extra round trips.
type Client struct {
	c         *Cluster
	view      *View
	fetch     func() *View // asks the membership service; replaced in tests
	Redirects int          // WrongOwnerError answers received
	Failovers int          // reads answered by a later replica because an earlier one was down
}

// NewClient returns a client holding the current view.
func (c *Cluster) NewClient() *Client {
	return &Client{c: c, view: c.m.View(), fetch: c.m.View}
}

// View returns the version the client routes with.
func (cl *Client) View() *View { return cl.view }

// Refresh fetches the current view (from the membership service).
func (cl *Client) Refresh() { cl.view = cl.fetch() }

// maxRedirects bounds how often one request follows a redirect, so a
// membership that changes on every try cannot keep a client looping: the
// first try and 3 more, then ErrNoOwnerAnswered.
const maxRedirects = 3

// Put writes key to every write owner that is up. It succeeds if at least
// one owner stored it (a down replica is repaired later by Stream).
func (cl *Client) Put(key, value string) error {
	for attempt := 0; attempt <= maxRedirects; attempt++ {
		owners, err := cl.view.WriteOwners(key, cl.c.rf)
		if err != nil {
			return err
		}
		it := Item{Value: value, Seq: cl.c.NextSeq()}
		stored := 0
		var wrong *WrongOwnerError
		for _, n := range owners {
			err := cl.c.ServePut(n, cl.view.Version, key, it)
			if errors.As(err, &wrong) {
				break
			}
			if err == nil {
				stored++
			}
		}
		if wrong != nil {
			// Owners that already stored this write keep it; the retry
			// has a higher Seq, so it simply replaces it. Idempotent.
			cl.Redirects++
			cl.Refresh()
			continue
		}
		if stored == 0 {
			return ErrNoOwnerAnswered
		}
		return nil
	}
	return ErrNoOwnerAnswered
}

// Get reads key from its first read owner that is up. found is false when
// that owner has no copy.
func (cl *Client) Get(key string) (value string, found bool, err error) {
	for attempt := 0; attempt <= maxRedirects; attempt++ {
		owners, err := cl.view.ReadOwners(key, cl.c.rf)
		if err != nil {
			return "", false, err
		}
		var wrong *WrongOwnerError
		for i, n := range owners {
			it, ok, err := cl.c.ServeGet(n, cl.view.Version, key)
			if errors.As(err, &wrong) {
				break
			}
			if errors.Is(err, ErrNodeDown) {
				continue
			}
			if i > 0 {
				cl.Failovers++
			}
			return it.Value, ok, nil
		}
		if wrong != nil {
			cl.Redirects++
			cl.Refresh()
			continue
		}
		return "", false, ErrNoOwnerAnswered
	}
	return "", false, ErrNoOwnerAnswered
}

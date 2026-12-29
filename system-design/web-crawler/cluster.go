// Distributed frontier: URLs partitioned to crawler nodes by host, each node
// with a Mercator frontier, a Bloom-backed seen test, adaptive politeness and
// a trap guard; hosts move when a node joins or dies, with nothing lost or
// committed twice.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"errors"
	"fmt"
	"hash/fnv"
	"math/rand/v2"
	"sort"
	"time"
)

// PartitionMode says how URLs are split between crawler nodes.
type PartitionMode string

const (
	// PartitionByHost sends every URL of a host to one node, so that node
	// alone decides when the host is contacted (politeness stays local)
	// and most links (which point to the same host) never leave the node.
	PartitionByHost PartitionMode = "host"
	// PartitionByURL hashes the whole URL. It spreads a big host evenly,
	// but every node fetches from every host on its own schedule: a host
	// with a 1 s crawl delay is hit by N nodes, up to N requests a second.
	// It is here to show that anomaly; it does not support rebalancing.
	PartitionByURL PartitionMode = "url"
)

// HostRing assigns keys to nodes by rendezvous (highest random weight)
// hashing: a key goes to the node with the highest hash(node, key). When a
// node joins it takes about 1/N of the keys, all from other nodes; when one
// leaves only its keys move, spread over the survivors. No virtual nodes
// are needed for balance, at the cost of O(N) work per lookup, which is
// nothing for tens of crawler nodes.
type HostRing struct{ members []string }

// NewHostRing returns a ring of the given members.
func NewHostRing(members ...string) *HostRing {
	m := append([]string(nil), members...)
	sort.Strings(m)
	return &HostRing{members: m}
}

// Members returns the members in sorted order.
func (r *HostRing) Members() []string { return append([]string(nil), r.members...) }

// Owner returns the member that owns key ("" with no members).
func (r *HostRing) Owner(key string) string {
	best, bestW := "", uint64(0)
	for _, m := range r.members {
		h := fnv.New64a()
		_, _ = h.Write([]byte(m))
		_, _ = h.Write([]byte{0})
		_, _ = h.Write([]byte(key))
		if w := mix64(h.Sum64()); best == "" || w > bestW {
			best, bestW = m, w
		}
	}
	return best
}

// ClusterConfig describes a crawler cluster; zero values take defaults.
type ClusterConfig struct {
	Nodes      []string
	Partition  PartitionMode // default PartitionByHost
	Frontier   MercatorConfig
	Politeness PolitenessConfig
	// ExpectedURLs sizes each node's Bloom filter (default 1,000,000) at
	// BloomBits bits per URL (default 10, about 1% false positives).
	ExpectedURLs int
	BloomBits    float64
	// Traps, if not nil, turns on the trap guard on every node.
	Traps *TrapConfig
	// MaxAttempts is how often a URL is tried when the host answers 429,
	// 503 or times out; default 3.
	MaxAttempts int
	// FetchTimeout bounds one fetch; after a node dies its hosts wait this
	// long past the node's last request before anyone contacts them, in
	// case a request was still in flight. Default 30 s.
	FetchTimeout time.Duration
	// Lease: a node leases no new URL more than Lease after its last
	// heartbeat. It must be shorter than the time the cluster takes to
	// declare a silent node dead, so a node cut off from the cluster stops
	// fetching before its hosts are given to someone else. Default 3 s.
	Lease time.Duration
	// NoFencing turns off the check that a result comes from the host's
	// current owner (to show the duplicate commit it prevents).
	NoFencing bool
	// Priority maps a newly found URL to a front queue; nil uses its
	// depth: min(depth, Priorities - 1).
	Priority func(Item) int
	// RobotsDelay returns a host's robots.txt Crawl-delay the first time a
	// node sees the host (a real node fetches robots.txt there); nil means
	// none.
	RobotsDelay func(host string) (time.Duration, bool)
	Seed        uint64
}

// Lease is one URL handed to a node's fetcher.
type Lease struct {
	Item        Item
	Node        string
	Incarnation int
	At          time.Time
}

// Outcome is what a fetch returned.
type Outcome struct {
	Status     int // 0: timeout or connection error
	Latency    time.Duration
	RetryAfter time.Duration
	Links      []string // normalised links found on the page
}

// ErrFenced rejects a result from a node that no longer owns the host
// (it was declared dead, or the host moved).
var ErrFenced = errors.New("result from a node that no longer owns the host")

// ClusterStats counts what the cluster did.
type ClusterStats struct {
	Accepted       int `json:"accepted"`        // new URLs that entered a frontier
	SeenAgain      int `json:"seen_again"`      // links to URLs already accepted
	Trapped        int `json:"trapped"`         // refused by a trap guard
	Committed      int `json:"committed"`       // answers recorded as final (any status but 429 and 503)
	Retries        int `json:"retries"`         // URLs re-queued after 429, 503 or a timeout
	GaveUp         int `json:"gave_up"`         // URLs dropped after MaxAttempts
	Fenced         int `json:"fenced"`          // results rejected by fencing
	Requeued       int `json:"requeued"`        // in-flight URLs of a dead node re-queued
	HostsMoved     int `json:"hosts_moved"`     // hosts handed off on a join
	HostsRecovered int `json:"hosts_recovered"` // hosts taken over from a dead node
	URLsMoved      int `json:"urls_moved"`      // queued URLs that changed node
	LinksLocal     int `json:"links_local"`     // links whose owner was the finding node
	LinksRemote    int `json:"links_remote"`    // links sent to another node
	RobotsFetches  int `json:"robots_fetches"`  // first sight of a host on a node
}

type urlState uint8

const (
	stateQueued urlState = iota
	stateLeased
	stateDone
)

type urlEntry struct {
	item     Item
	state    urlState
	attempts int
}

// hostRecord is the durable record of one host: which node owns it and
// every URL accepted for it with its state. In production it lives in a
// replicated store (Heritrix and BUbiNG keep the frontier on disk; a
// cluster keeps it in something like a replicated key-value store), so it
// survives a node's crash. Nodes keep the fast copies (frontier, Bloom
// filter) in memory and write through to it.
type hostRecord struct {
	owner     string
	entries   map[string]*urlEntry
	order     []string // accepted order, for a deterministic rebuild
	lastLease time.Time
	// nextAllowed is when the last completed fetch said the host may next be
	// contacted, so a Retry-After survives the owner's crash.
	nextAllowed time.Time
	robots      time.Duration
	hasRobots   bool
	inbox       []Item // links routed while the owner was down
}

// CrawlNode is one crawler machine.
type CrawlNode struct {
	Name        string
	incarnation int
	frontier    *MercatorFrontier
	seen        *SeenTest
	polite      *Politeness
	traps       *TrapGuard
	leaseUntil  time.Time
	alive       bool // a member (not yet declared dead)
	crashed     bool // its memory is gone; it leases and completes nothing
	inflight    map[string]Lease
	moving      map[string]string // host -> new owner, handed off after the in-flight fetch
	robotsSeen  map[string]bool
}

// Cluster is the distributed crawl: membership, the host-ownership table,
// the durable host records and every node's in-memory state. It is driven
// from one goroutine (the load-test simulation, or a test); a real cluster
// runs the same steps as messages between machines.
type Cluster struct {
	cfg     ClusterConfig
	ring    *HostRing
	nodes   map[string]*CrawlNode
	records map[string]*hostRecord
	rng     *rand.Rand
	stats   ClusterStats
}

// NewCluster starts a cluster of cfg.Nodes; every node holds a lease
// until now + Lease.
func NewCluster(cfg ClusterConfig, now time.Time) *Cluster {
	if cfg.Partition == "" {
		cfg.Partition = PartitionByHost
	}
	if cfg.ExpectedURLs <= 0 {
		cfg.ExpectedURLs = 1_000_000
	}
	if cfg.BloomBits <= 0 {
		cfg.BloomBits = 10
	}
	if cfg.MaxAttempts <= 0 {
		cfg.MaxAttempts = 3
	}
	if cfg.FetchTimeout <= 0 {
		cfg.FetchTimeout = 30 * time.Second
	}
	if cfg.Lease <= 0 {
		cfg.Lease = 3 * time.Second
	}
	if cfg.Frontier.Priorities <= 0 {
		cfg.Frontier.Priorities = 3
	}
	c := &Cluster{cfg: cfg, nodes: map[string]*CrawlNode{}, records: map[string]*hostRecord{},
		rng: rand.New(rand.NewPCG(cfg.Seed, cfg.Seed^0x5bd1e995))}
	for _, n := range cfg.Nodes {
		c.addNode(n, now)
	}
	c.ring = NewHostRing(c.members()...)
	return c
}

func (c *Cluster) addNode(name string, now time.Time) *CrawlNode {
	inc := 1
	if old, ok := c.nodes[name]; ok {
		inc = old.incarnation + 1 // a node that comes back starts empty, as a new incarnation
	}
	n := &CrawlNode{Name: name, incarnation: inc, frontier: NewMercatorFrontier(c.cfg.Frontier),
		seen: NewSeenTest(c.cfg.ExpectedURLs, c.cfg.BloomBits), polite: NewPoliteness(c.cfg.Politeness),
		leaseUntil: now.Add(c.cfg.Lease), alive: true, inflight: map[string]Lease{}, moving: map[string]string{},
		robotsSeen: map[string]bool{}}
	if c.cfg.Traps != nil {
		n.traps = NewTrapGuard(*c.cfg.Traps)
	}
	c.nodes[name] = n
	return n
}

func (c *Cluster) members() []string {
	var out []string
	for name, n := range c.nodes {
		if n.alive {
			out = append(out, name)
		}
	}
	sort.Strings(out)
	return out
}

// Members returns the live members in sorted order.
func (c *Cluster) Members() []string { return c.ring.Members() }

// Stats returns a copy of the counters.
func (c *Cluster) Stats() ClusterStats { return c.stats }

func (c *Cluster) record(host string) *hostRecord {
	r := c.records[host]
	if r == nil {
		r = &hostRecord{entries: map[string]*urlEntry{}}
		c.records[host] = r
	}
	return r
}

// Owner is the node that holds host's state now ("" if the host is new
// and would go to the ring's owner). During a hand-off it is still the old
// owner: links are routed to whoever holds the seen set, never ahead of it.
func (c *Cluster) Owner(host string) string {
	if r, ok := c.records[host]; ok && r.owner != "" {
		return r.owner
	}
	return c.ring.Owner(host)
}

func (c *Cluster) ownerOf(it Item) string {
	if c.cfg.Partition == PartitionByURL {
		return c.ring.Owner(it.URL)
	}
	return c.Owner(it.Host)
}

// Seed routes the seed URLs (depth 0) to their owners.
func (c *Cluster) Seed(urls []string, now time.Time) {
	for _, u := range urls {
		c.route(Item{URL: u, Host: HostOf(u)}, "", now)
	}
}

// route delivers a found URL to its owner, who runs the seen test.
func (c *Cluster) route(it Item, from string, now time.Time) {
	owner := c.ownerOf(it)
	if from != "" {
		if owner == from {
			c.stats.LinksLocal++
		} else {
			c.stats.LinksRemote++
		}
	}
	n := c.nodes[owner]
	if n == nil || n.crashed || !n.alive {
		// The owner is down and not yet replaced: keep the URL in the
		// host's durable inbox for whoever takes the host over.
		r := c.record(it.Host)
		if r.owner == "" {
			r.owner = owner
		}
		r.inbox = append(r.inbox, it)
		return
	}
	c.accept(n, it, now)
}

// accept runs the filters on the owning node: session ids removed, trap
// structure, the seen test, the per-pattern cap, then the frontier.
func (c *Cluster) accept(n *CrawlNode, it Item, now time.Time) {
	if n.traps != nil {
		it.URL = n.traps.Clean(it.URL)
		if n.traps.Structure(it.URL) != "" {
			c.stats.Trapped++
			return
		}
	}
	if !n.seen.Add(it.URL) {
		c.stats.SeenAgain++
		return
	}
	if n.traps != nil && n.traps.Admit(it.URL) != "" {
		c.stats.Trapped++
		return
	}
	r := c.record(it.Host)
	if r.owner == "" {
		r.owner = n.Name
	}
	if !n.robotsSeen[it.Host] {
		n.robotsSeen[it.Host] = true
		c.stats.RobotsFetches++
		if c.cfg.RobotsDelay != nil {
			if d, ok := c.cfg.RobotsDelay(it.Host); ok {
				r.robots, r.hasRobots = d, true
				n.polite.SetRobotsDelay(it.Host, d)
			}
		}
	}
	if c.cfg.Priority != nil {
		it.Priority = c.cfg.Priority(it)
	} else {
		it.Priority = min(it.Depth, c.cfg.Frontier.Priorities-1)
	}
	if _, ok := r.entries[it.URL]; ok {
		// Already in the durable record (only possible if a seen slice was
		// lost); the record wins, so the URL is not queued twice.
		c.stats.SeenAgain++
		return
	}
	r.order = append(r.order, it.URL)
	r.entries[it.URL] = &urlEntry{item: it, state: stateQueued}
	n.frontier.Push(it)
	c.stats.Accepted++
}

// Heartbeat renews node's lease; a node cut off from the cluster stops
// receiving them and stops leasing URLs when the lease runs out.
func (c *Cluster) Heartbeat(node string, now time.Time) {
	if n := c.nodes[node]; n != nil && n.alive && !n.crashed {
		n.leaseUntil = now.Add(c.cfg.Lease)
	}
}

// Next hands node the next URL it may fetch at now. Every lease is written
// through to the host's durable record, and that write is refused for a node
// that has been declared dead: from that moment it leases nothing, whatever
// its own lease says.
func (c *Cluster) Next(node string, now time.Time) (Lease, bool) {
	n := c.nodes[node]
	if n == nil || n.crashed || !n.alive || now.After(n.leaseUntil) {
		return Lease{}, false
	}
	it, ok := n.frontier.Pop(now)
	if !ok {
		return Lease{}, false
	}
	l := Lease{Item: it, Node: node, Incarnation: n.incarnation, At: now}
	n.inflight[it.Host] = l
	r := c.record(it.Host)
	if e := r.entries[it.URL]; e != nil {
		e.state = stateLeased
	}
	r.lastLease = now
	return l, true
}

// NextReady is when node may next lease a URL (ok false if it has none
// queued for an idle host, or cannot lease).
func (c *Cluster) NextReady(node string) (time.Time, bool) {
	n := c.nodes[node]
	if n == nil || n.crashed || !n.alive {
		return time.Time{}, false
	}
	return n.frontier.NextReady()
}

// Complete records the outcome of a lease at now: politeness, retries,
// the commit and the links. With fencing on (the default), a result from
// a node that no longer owns the host, or from an old incarnation, is
// rejected with ErrFenced and changes nothing.
func (c *Cluster) Complete(l Lease, out Outcome, now time.Time) error {
	n := c.nodes[l.Node]
	if n != nil && n.crashed && n.incarnation == l.Incarnation {
		return fmt.Errorf("%s has crashed: its result is lost", l.Node)
	}
	host := l.Item.Host
	r := c.record(host)
	owner := r.owner
	if c.cfg.Partition == PartitionByURL {
		owner = c.ring.Owner(l.Item.URL)
	}
	if !c.cfg.NoFencing && (n == nil || n.incarnation != l.Incarnation || owner != l.Node) {
		c.stats.Fenced++
		return fmt.Errorf("%w: %s from %s#%d (owner %s)", ErrFenced, l.Item.URL, l.Node, l.Incarnation, owner)
	}
	if n == nil {
		return fmt.Errorf("no node %s", l.Node)
	}
	delete(n.inflight, host)
	next := n.polite.Observe(host, now, out.Latency, out.Status, out.RetryAfter)
	if Overloaded(out.Status) && next.After(now) {
		// Jitter (up to +20%) so hosts that failed together do not all
		// come back at the same instant.
		next = next.Add(time.Duration(c.rng.Float64() * 0.2 * float64(next.Sub(now))))
	}
	e := r.entries[l.Item.URL]
	if e == nil {
		e = &urlEntry{item: l.Item}
		r.entries[l.Item.URL] = e
		r.order = append(r.order, l.Item.URL)
	}
	if Overloaded(out.Status) {
		e.attempts++
		if e.attempts < c.cfg.MaxAttempts {
			e.state = stateQueued
			n.frontier.Push(e.item)
			c.stats.Retries++
		} else {
			e.state = stateDone
			e.attempts = 0 // a later revisit gets all its tries again
			c.stats.GaveUp++
		}
	} else {
		e.state = stateDone
		e.attempts = 0
		c.stats.Committed++
		for _, link := range out.Links {
			c.route(Item{URL: link, Host: HostOf(link), Depth: l.Item.Depth + 1, Parent: l.Item.URL}, l.Node, now)
		}
	}
	r.nextAllowed = next
	n.frontier.Done(host, next)
	if to, ok := n.moving[host]; ok {
		delete(n.moving, host)
		c.handOff(host, n, c.nodes[to])
	}
	return nil
}

// Revisit puts an already fetched URL back in its owner's frontier for a
// recrawl (it bypasses the seen test) with the given priority.
func (c *Cluster) Revisit(u string, priority int, now time.Time) bool {
	host := HostOf(u)
	r, ok := c.records[host]
	if !ok {
		return false
	}
	e := r.entries[u]
	if e == nil || e.state != stateDone {
		return false
	}
	n := c.nodes[c.ownerOf(e.item)]
	if n == nil || n.crashed || !n.alive {
		return false // the owner is down: try again after the host has moved
	}
	e.item.Priority = priority
	e.state = stateQueued
	n.frontier.Push(e.item)
	return true
}

// Join adds a node. Every host the ring now gives it moves from its
// current owner: at once if the host is idle, or right after its in-flight
// fetch ends, so two nodes never have a request in flight to one host.
// The queued URLs, the seen slice, the robots delay, the politeness state
// (response time, back-off), the trap guard's counts and the next-allowed
// time move with it. Hosts whose last owner died with no node left to take
// them are rebuilt from their durable records first.
func (c *Cluster) Join(name string, now time.Time) error {
	if c.cfg.Partition != PartitionByHost {
		return errors.New("rebalancing needs PartitionByHost")
	}
	if n, ok := c.nodes[name]; ok && n.alive {
		return fmt.Errorf("%s is already a member", name)
	}
	var orphans []string
	for _, host := range c.sortedHosts() {
		if o := c.nodes[c.records[host].owner]; o == nil || !o.alive {
			orphans = append(orphans, host)
		}
	}
	to := c.addNode(name, now)
	c.ring = NewHostRing(c.members()...)
	for _, host := range orphans {
		c.recoverHost(host, now)
	}
	for _, host := range c.sortedHosts() {
		r := c.records[host]
		if c.ring.Owner(host) != name || r.owner == name {
			continue
		}
		from := c.nodes[r.owner]
		if from == nil || from.crashed || !from.alive {
			continue // the dead node's hosts move when it is removed
		}
		if from.frontier.Busy(host) {
			from.moving[host] = name
			continue
		}
		c.handOff(host, from, to)
	}
	return nil
}

func (c *Cluster) handOff(host string, from, to *CrawlNode) {
	if to == nil || !to.alive || to.crashed {
		return
	}
	items, next, ok := from.frontier.TakeHost(host)
	if !ok {
		return
	}
	r := c.record(host)
	to.seen.ImportHost(from.seen.ExportHost(host))
	from.seen.DropHost(host)
	to.polite.giveHost(host, from.polite.takeHost(host))
	if r.hasRobots {
		to.polite.SetRobotsDelay(host, r.robots)
	}
	if to.traps != nil {
		to.traps.RestoreHost(host, r.order)
	}
	to.robotsSeen[host] = true // the robots rules travel with the host
	to.frontier.GiveHost(host, items, next)
	r.owner = to.Name
	c.stats.HostsMoved++
	c.stats.URLsMoved += len(items)
}

// Crash makes a node lose its memory: it leases and completes nothing
// more. The cluster does not know yet; RemoveNode is the failure
// detector's verdict.
func (c *Cluster) Crash(name string) {
	if n := c.nodes[name]; n != nil {
		n.crashed = true
	}
}

// RemoveNode declares a node dead and gives its hosts to the survivors.
// Each host is rebuilt from its durable record: every accepted URL goes
// into the new owner's seen test, every URL not yet done (queued, or
// leased by the dead node and so maybe never fetched) back into a
// frontier, and links routed to the dead node in the meantime are run
// through the seen test. The host then waits FetchTimeout plus its delay
// past the dead node's last request, in case that request is still in
// flight, and longer if a Retry-After had paused it. (The back-off itself was
// only in the dead node's memory and starts again.) The dead incarnation is
// fenced: it gets no more leases and its late results are rejected.
//
// If it was the last node there is no one to give its hosts to: RemoveNode
// returns an error, and the hosts wait in their records for the next Join.
func (c *Cluster) RemoveNode(name string, now time.Time) error {
	if c.cfg.Partition != PartitionByHost {
		return errors.New("rebalancing needs PartitionByHost")
	}
	dead := c.nodes[name]
	if dead == nil || !dead.alive {
		return fmt.Errorf("%s is not a member", name)
	}
	dead.alive = false
	c.ring = NewHostRing(c.members()...)
	if len(c.ring.members) == 0 {
		return errors.New("no node left")
	}
	for _, host := range c.sortedHosts() {
		if c.records[host].owner == name {
			c.recoverHost(host, now)
		}
	}
	return nil
}

// recoverHost gives a host whose owner is dead to the ring's new owner,
// rebuilt from its durable record.
func (c *Cluster) recoverHost(host string, now time.Time) {
	r := c.records[host]
	to := c.nodes[c.ring.Owner(host)]
	var items []Item
	for _, u := range r.order {
		e := r.entries[u]
		switch e.state {
		case stateLeased:
			e.state = stateQueued
			c.stats.Requeued++
			items = append(items, e.item)
		case stateQueued:
			items = append(items, e.item)
		}
	}
	to.seen.ImportHost(r.order)
	if to.traps != nil {
		to.traps.RestoreHost(host, r.order)
	}
	if len(r.order) > 0 { // else the host is new, and accept asks for its robots.txt
		to.robotsSeen[host] = true
	}
	if r.hasRobots {
		to.polite.SetRobotsDelay(host, r.robots)
	}
	delay := to.polite.Delay(host)
	next := now
	if !r.lastLease.IsZero() {
		if t := r.lastLease.Add(c.cfg.FetchTimeout + delay); t.After(next) {
			next = t
		}
	}
	if r.nextAllowed.After(next) {
		next = r.nextAllowed
	}
	to.frontier.GiveHost(host, items, next)
	r.owner = to.Name
	c.stats.HostsRecovered++
	c.stats.URLsMoved += len(items)
	inbox := r.inbox
	r.inbox = nil
	for _, it := range inbox {
		c.accept(to, it, now)
	}
}

func (c *Cluster) sortedHosts() []string {
	hosts := make([]string, 0, len(c.records))
	for h := range c.records {
		hosts = append(hosts, h)
	}
	sort.Strings(hosts)
	return hosts
}

// NodeStatus is one node's view, for tests, metrics and the load test.
type NodeStatus struct {
	Name        string    `json:"name"`
	Incarnation int       `json:"incarnation"`
	Alive       bool      `json:"alive"`
	Crashed     bool      `json:"crashed"`
	Queued      int       `json:"queued"`
	InFlight    int       `json:"in_flight"`
	Hosts       int       `json:"hosts"`
	SeenURLs    int       `json:"seen_urls"`
	Seen        SeenStats `json:"seen"`
	BloomBytes  int       `json:"bloom_bytes"`
	BackQueues  int       `json:"back_queues"`
	Trapped     int       `json:"trapped"`
}

// Node returns the status of one node.
func (c *Cluster) Node(name string) (NodeStatus, bool) {
	n := c.nodes[name]
	if n == nil {
		return NodeStatus{}, false
	}
	s := NodeStatus{Name: name, Incarnation: n.incarnation, Alive: n.alive, Crashed: n.crashed,
		Queued: n.frontier.Len(), InFlight: len(n.inflight), SeenURLs: n.seen.Len(), Seen: n.seen.Stats,
		BloomBytes: n.seen.Filter().Bytes(), BackQueues: n.frontier.BackQueueCount()}
	for _, r := range c.records {
		if r.owner == name {
			s.Hosts++
		}
	}
	if n.traps != nil {
		for _, v := range n.traps.Trapped {
			s.Trapped += v
		}
	}
	return s, true
}

// NodeNames returns every node ever added, sorted.
func (c *Cluster) NodeNames() []string {
	out := make([]string, 0, len(c.nodes))
	for name := range c.nodes {
		out = append(out, name)
	}
	sort.Strings(out)
	return out
}

// Audit counts, over every durable host record, the URLs not yet done,
// and the URLs held by live nodes (queued in a frontier or in flight).
// Once every dead node has been removed the two are equal: no accepted URL
// is lost, and none is held twice.
func (c *Cluster) Audit() (pending, held int) {
	for _, r := range c.records {
		for _, e := range r.entries {
			if e.state != stateDone {
				pending++
			}
		}
	}
	for _, n := range c.nodes {
		if n.alive && !n.crashed {
			held += n.frontier.Len() + len(n.inflight)
		}
	}
	return pending, held
}

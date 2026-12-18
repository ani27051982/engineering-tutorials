// A document server: the process that owns some documents. For each open
// document it keeps the authoritative OT Document in memory, the presence
// table, and a channel that wakes long-polls and SSE streams on every
// commit.
//
// The write path of one operation:
//
//	check the role (every op) -> check the lease is still ours ->
//	transform past concurrent ops -> append to the op log (fenced by the
//	lease epoch) -> commit in memory -> acknowledge -> wake readers
//
// With AckBeforeLog (the lost-op bug) the log append moves after the
// acknowledgement, into a background flush, which is faster and loses every
// acknowledged-but-unflushed operation when the server crashes.
//
// Author: Animesh Kumar Dubey
package collab

import (
	"errors"
	"fmt"
	"sort"
	"sync"
	"time"
)

// ErrNotOwner means this node does not own the document (any more).
var ErrNotOwner = errors.New("node does not own the document")

// ErrNodeDown means the node has crashed.
var ErrNodeDown = errors.New("node is down")

// NodeConfig configures a document server.
type NodeConfig struct {
	ID     string
	Store  *Store
	Leases *LeaseTable
	Clock  Clock

	// AckBeforeLog acknowledges before the op log write (the bug).
	AckBeforeLog bool
	// SnapshotEvery writes a snapshot every N revisions (0: never).
	SnapshotEvery int
	// KeepLog is how many log entries before the newest snapshot are kept
	// for clients that come back from offline with an old base revision.
	KeepLog int
	// PresenceInterval is the minimum time between two broadcasts of one
	// client's cursor.
	PresenceInterval time.Duration
	// RoleCacheTTL caches a user's role: 0 checks the ACL store on every
	// op, > 0 caches for that long and is invalidated when sharing changes,
	// < 0 is the connect-time-only bug (cached forever, never invalidated).
	RoleCacheTTL time.Duration
	// Publish, if set, receives the text of changed documents once per
	// Tick (the viewer relay).
	Publish func(doc string, rev int, text string, at time.Time)
	Metrics *Metrics
}

type liveDoc struct {
	doc      *Document
	lease    Lease
	presence *Presence
	changed  chan struct{}

	unflushed     []Entry // ack-before-log only
	lastSnap      int
	lastPublished int
	presenceSeq   int
	presenceBatch []Cursor
	comments      []Comment // anchored at the current revision
}

type roleEntry struct {
	role    Role
	expires time.Time
}

// Node is one document server.
type Node struct {
	ID    string
	cfg   NodeConfig
	clock Clock

	mu         sync.Mutex
	alive      bool
	docs       map[string]*liveDoc
	roles      map[string]roleEntry // doc + "\x00" + user
	transforms int
}

// Transforms returns the transform calls this node has made (all documents).
func (n *Node) Transforms() int {
	n.mu.Lock()
	defer n.mu.Unlock()
	return n.transforms
}

// NewNode creates a live node.
func NewNode(cfg NodeConfig) *Node {
	if cfg.PresenceInterval == 0 {
		cfg.PresenceInterval = 100 * time.Millisecond
	}
	return &Node{ID: cfg.ID, cfg: cfg, clock: clockOrReal(cfg.Clock), alive: true, docs: map[string]*liveDoc{}, roles: map[string]roleEntry{}}
}

// Alive reports whether the node is running.
func (n *Node) Alive() bool {
	n.mu.Lock()
	defer n.mu.Unlock()
	return n.alive
}

// Has reports whether the node has doc open.
func (n *Node) Has(doc string) bool {
	n.mu.Lock()
	defer n.mu.Unlock()
	_, ok := n.docs[doc]
	return ok && n.alive
}

// DocsOpen returns the number of open documents.
func (n *Node) DocsOpen() int {
	n.mu.Lock()
	defer n.mu.Unlock()
	return len(n.docs)
}

// Open loads doc from the newest snapshot plus the log tail and serves it
// under lease.
func (n *Node) Open(doc string, lease Lease) (*Document, error) {
	snap, tail, err := n.cfg.Store.Load(doc)
	if err != nil {
		return nil, err
	}
	// Keep the retention window of history before the snapshot too, or
	// every client a few revisions behind would be told to reload.
	before := n.cfg.Store.ReadRange(doc, snap.Rev-n.cfg.KeepLog, snap.Rev)
	d, err := LoadDocumentWithHistory(doc, snap, before, tail)
	if err != nil {
		return nil, err
	}
	// Comments were stored anchored at some revision: move them to now.
	comments := n.cfg.Store.Comments(doc)
	for i := range comments {
		if es, err := d.Since(comments[i].Rev); err == nil {
			for _, e := range es {
				comments[i].Pos = TransformIndex(e.Op, comments[i].Pos, true)
			}
		}
		comments[i].Rev = d.Rev()
	}
	n.mu.Lock()
	defer n.mu.Unlock()
	if !n.alive {
		return nil, ErrNodeDown
	}
	n.docs[doc] = &liveDoc{doc: d, lease: lease, presence: NewPresence(n.cfg.PresenceInterval), changed: make(chan struct{}),
		lastSnap: snap.Rev, lastPublished: -1, comments: comments}
	return d, nil
}

func (n *Node) live(doc string) (*liveDoc, error) {
	if !n.alive {
		return nil, ErrNodeDown
	}
	ld, ok := n.docs[doc]
	if !ok {
		return nil, ErrNotOwner
	}
	return ld, nil
}

// role returns the user's role, through the role cache.
func (n *Node) role(doc, user string) Role {
	ttl := n.cfg.RoleCacheTTL
	if ttl == 0 {
		return n.cfg.Store.RoleOf(doc, user)
	}
	key := doc + "\x00" + user
	now := n.clock.Now()
	if e, ok := n.roles[key]; ok && (ttl < 0 || now.Before(e.expires)) {
		return e.role
	}
	r := n.cfg.Store.RoleOf(doc, user)
	n.roles[key] = roleEntry{role: r, expires: now.Add(ttl)}
	return r
}

// InvalidateRoles drops cached roles of doc (sharing changed). The
// connect-time-only bug (RoleCacheTTL < 0) ignores it.
func (n *Node) InvalidateRoles(doc string) {
	n.mu.Lock()
	defer n.mu.Unlock()
	if n.cfg.RoleCacheTTL < 0 {
		return
	}
	for k := range n.roles {
		if len(k) > len(doc) && k[:len(doc)] == doc && k[len(doc)] == 0 {
			delete(n.roles, k)
		}
	}
}

// Authorize checks that user may do action on doc.
func (n *Node) Authorize(doc, user string, a Action) error {
	n.mu.Lock()
	defer n.mu.Unlock()
	return Check(n.role(doc, user), a)
}

// Submit accepts one operation from a client.
func (n *Node) Submit(doc, user, client string, seq, baseRev int, op Op) (Entry, bool, error) {
	start := n.clock.Now()
	n.mu.Lock()
	defer n.mu.Unlock()
	ld, err := n.live(doc)
	if err != nil {
		return Entry{}, false, err
	}
	if err := Check(n.role(doc, user), ActEdit); err != nil {
		n.cfg.Metrics.inc(func(m *Metrics) *CounterVec { return m.Ops }, 1, "forbidden")
		return Entry{}, false, err
	}
	now := n.clock.Now()
	if !now.Before(ld.lease.Expires) {
		// Our own view says the lease ran out: stop accepting writes. The
		// log's fencing check covers the case where our clock is wrong.
		delete(n.docs, doc)
		return Entry{}, false, fmt.Errorf("%w: lease on %s expired", ErrNotOwner, doc)
	}
	var persist func(Entry) error
	if !n.cfg.AckBeforeLog {
		epoch := ld.lease.Epoch
		persist = func(e Entry) error { return n.cfg.Store.Append(doc, epoch, e) }
	}
	before := ld.doc.Transforms
	e, dup, err := ld.doc.Submit(client, user, seq, baseRev, op, now, persist)
	n.transforms += ld.doc.Transforms - before
	n.cfg.Metrics.inc(func(m *Metrics) *CounterVec { return m.Transforms }, float64(ld.doc.Transforms-before), "server")
	if err != nil {
		outcome := "error"
		switch {
		case errors.Is(err, ErrTooOld):
			outcome = "too_old"
		case errors.Is(err, ErrFuture):
			outcome = "future"
		case errors.Is(err, ErrFenced), errors.Is(err, ErrConflict):
			outcome = "fenced"
			delete(n.docs, doc) // someone else owns it now
		case errors.Is(err, ErrStoreDown):
			outcome = "log_unavailable"
		case errors.Is(err, ErrBadOp):
			outcome = "bad_op"
		}
		n.cfg.Metrics.inc(func(m *Metrics) *CounterVec { return m.Ops }, 1, outcome)
		return Entry{}, false, err
	}
	if dup {
		n.cfg.Metrics.inc(func(m *Metrics) *CounterVec { return m.Ops }, 1, "duplicate")
		return e, true, nil
	}
	if n.cfg.AckBeforeLog {
		ld.unflushed = append(ld.unflushed, e)
	}
	ld.presence.Transform(e.Op, client)
	for i := range ld.comments {
		ld.comments[i].Pos = TransformIndex(e.Op, ld.comments[i].Pos, true)
		ld.comments[i].Rev = e.Rev
	}
	ld.wake()
	n.maybeSnapshot(doc, ld)
	n.cfg.Metrics.inc(func(m *Metrics) *CounterVec { return m.Ops }, 1, "applied")
	n.cfg.Metrics.observeOp(n.clock.Now().Sub(start).Seconds())
	return e, false, nil
}

func (ld *liveDoc) wake() {
	close(ld.changed)
	ld.changed = make(chan struct{})
}

func (n *Node) maybeSnapshot(doc string, ld *liveDoc) {
	every := n.cfg.SnapshotEvery
	if every <= 0 || ld.doc.Rev()-ld.lastSnap < every || len(ld.unflushed) > 0 {
		return
	}
	if err := n.cfg.Store.SaveSnapshot(doc, ld.lease.Epoch, ld.doc.Snapshot(n.clock.Now())); err != nil {
		return
	}
	ld.lastSnap = ld.doc.Rev()
	_ = n.cfg.Store.PutComments(doc, ld.comments) // re-anchor at the snapshot
	n.cfg.Metrics.inc(func(m *Metrics) *CounterVec { return m.Snapshots }, 1, n.ID)
	keepFrom := ld.doc.Rev() - n.cfg.KeepLog
	if keepFrom > 0 {
		dropped := n.cfg.Store.Compact(doc, keepFrom)
		n.cfg.Metrics.inc(func(m *Metrics) *CounterVec { return m.Compacted }, float64(dropped), n.ID)
		ld.doc.TrimHistory(keepFrom)
	}
}

// Read returns the current revision and text.
func (n *Node) Read(doc string) (int, string, error) {
	n.mu.Lock()
	defer n.mu.Unlock()
	ld, err := n.live(doc)
	if err != nil {
		return 0, "", err
	}
	return ld.doc.Rev(), ld.doc.Text(), nil
}

// Since returns the entries after rev, the current revision and a channel
// that is closed on the next commit (for long-polls and SSE).
func (n *Node) Since(doc string, rev int) ([]Entry, int, <-chan struct{}, error) {
	n.mu.Lock()
	defer n.mu.Unlock()
	ld, err := n.live(doc)
	if err != nil {
		return nil, 0, nil, err
	}
	if rev < ld.doc.HistoryStart() {
		// Older than memory: the log may still have it.
		es, err := n.cfg.Store.ReadFrom(doc, rev)
		if err != nil {
			return nil, 0, nil, err
		}
		if len(es) > 0 && es[len(es)-1].Rev > ld.doc.Rev() {
			es = es[:ld.doc.Rev()-rev]
		}
		return es, ld.doc.Rev(), ld.changed, nil
	}
	es, err := ld.doc.Since(rev)
	return es, ld.doc.Rev(), ld.changed, err
}

// UpdateCursor records a cursor made at revision rev and returns whether it
// is broadcast now (false: coalesced into the next tick).
func (n *Node) UpdateCursor(doc, user, client string, rev, pos int) (bool, Cursor, error) {
	n.mu.Lock()
	defer n.mu.Unlock()
	ld, err := n.live(doc)
	if err != nil {
		return false, Cursor{}, err
	}
	if err := Check(n.role(doc, user), ActRead); err != nil {
		return false, Cursor{}, err
	}
	es, err := ld.doc.Since(rev)
	if err != nil {
		return false, Cursor{}, err
	}
	for _, e := range es {
		pos = TransformIndex(e.Op, pos, e.Client == client)
	}
	pos = max(0, min(pos, ld.doc.Len()))
	now := n.clock.Now()
	sent := ld.presence.Update(client, user, pos, now)
	c := Cursor{Client: client, User: user, Pos: pos, At: now}
	if sent {
		ld.presenceSeq++
		ld.presenceBatch = []Cursor{c}
		ld.wake()
		n.cfg.Metrics.inc(func(m *Metrics) *CounterVec { return m.Presence }, 1, "broadcast")
	} else {
		n.cfg.Metrics.inc(func(m *Metrics) *CounterVec { return m.Presence }, 1, "coalesced")
	}
	return sent, c, nil
}

// Cursors returns every participant's cursor and the presence sequence
// number (it grows with every broadcast).
func (n *Node) Cursors(doc string) ([]Cursor, int, error) {
	n.mu.Lock()
	defer n.mu.Unlock()
	ld, err := n.live(doc)
	if err != nil {
		return nil, 0, err
	}
	return ld.presence.All(), ld.presenceSeq, nil
}

// AddComment anchors a comment at pos in revision rev (commenter or above).
// The anchor sticks to the character after it: text typed exactly at the
// anchor goes before it, so a comment on a word stays on that word.
func (n *Node) AddComment(doc, user string, rev, pos int, text string) (Comment, error) {
	n.mu.Lock()
	defer n.mu.Unlock()
	ld, err := n.live(doc)
	if err != nil {
		return Comment{}, err
	}
	if err := Check(n.role(doc, user), ActComment); err != nil {
		return Comment{}, err
	}
	es, err := ld.doc.Since(rev)
	if err != nil {
		return Comment{}, err
	}
	for _, e := range es {
		pos = TransformIndex(e.Op, pos, true)
	}
	c := Comment{ID: len(ld.comments) + 1, User: user, Text: text, Pos: max(0, min(pos, ld.doc.Len())), Rev: ld.doc.Rev()}
	ld.comments = append(ld.comments, c)
	if err := n.cfg.Store.PutComments(doc, ld.comments); err != nil {
		return Comment{}, err
	}
	return c, nil
}

// Comments returns the comments with anchors at the current revision.
func (n *Node) Comments(doc string) ([]Comment, error) {
	n.mu.Lock()
	defer n.mu.Unlock()
	ld, err := n.live(doc)
	if err != nil {
		return nil, err
	}
	return append([]Comment(nil), ld.comments...), nil
}

// Restore makes the document's text equal to what it was at revision rev,
// as a new operation by user (history is never rewritten, and the restore
// transforms against concurrent edits like any other op).
func (n *Node) Restore(doc, user string, rev int) (Entry, error) {
	old, err := n.cfg.Store.TextAt(doc, rev)
	if err != nil {
		return Entry{}, err
	}
	n.mu.Lock()
	ld, err := n.live(doc)
	if err != nil {
		n.mu.Unlock()
		return Entry{}, err
	}
	cur, base := ld.doc.Runes(), ld.doc.Rev()
	op := Diff(cur, []rune(old))
	n.mu.Unlock()
	e, _, err := n.Submit(doc, user, "restore:"+user, base+1, base, op)
	return e, err
}

// Flush writes acknowledged-but-unlogged operations (ack-before-log mode).
func (n *Node) Flush() {
	n.mu.Lock()
	defer n.mu.Unlock()
	if !n.alive {
		return
	}
	for doc, ld := range n.docs {
		if len(ld.unflushed) == 0 {
			continue
		}
		if err := n.cfg.Store.Append(doc, ld.lease.Epoch, ld.unflushed...); err != nil {
			continue // retried on the next flush
		}
		ld.unflushed = nil
		n.maybeSnapshot(doc, ld)
	}
}

// Tick runs the periodic work: flush, renew leases (dropping documents we
// can no longer renew), publish changed documents to the viewer relay and
// broadcast the batch of coalesced cursors. It returns the documents whose
// lease could not be renewed.
func (n *Node) Tick() []string {
	n.Flush()
	n.mu.Lock()
	defer n.mu.Unlock()
	if !n.alive {
		return nil
	}
	now := n.clock.Now()
	var lost []string
	for _, doc := range n.sortedDocs() {
		ld := n.docs[doc]
		l, err := n.cfg.Leases.Renew(doc, n.ID, ld.lease.Epoch)
		if err != nil {
			lost = append(lost, doc)
			delete(n.docs, doc)
			continue
		}
		ld.lease = l
		if n.cfg.Publish != nil && ld.lastPublished != ld.doc.Rev() {
			n.cfg.Publish(doc, ld.doc.Rev(), ld.doc.Text(), now)
			ld.lastPublished = ld.doc.Rev()
		}
		if batch := ld.presence.Flush(now); len(batch) > 0 {
			ld.presenceSeq++
			ld.presenceBatch = batch
			ld.wake()
		}
	}
	return lost
}

func (n *Node) sortedDocs() []string {
	out := make([]string, 0, len(n.docs))
	for d := range n.docs {
		out = append(out, d)
	}
	sort.Strings(out)
	return out
}

// Close gives a document up on purpose (rebalancing): flush, snapshot,
// release the lease. The next request opens it on its new owner.
func (n *Node) Close(doc string) error {
	n.Flush()
	n.mu.Lock()
	defer n.mu.Unlock()
	ld, err := n.live(doc)
	if err != nil {
		return err
	}
	if len(ld.unflushed) > 0 {
		return fmt.Errorf("cannot close %s: %d operations not logged", doc, len(ld.unflushed))
	}
	_ = n.cfg.Store.SaveSnapshot(doc, ld.lease.Epoch, ld.doc.Snapshot(n.clock.Now()))
	n.cfg.Leases.Release(doc, n.ID, ld.lease.Epoch)
	delete(n.docs, doc)
	ld.wake()
	return nil
}

// Crash stops the node abruptly: memory is gone, leases are not released
// (they expire). It returns the acknowledged operations that were never
// logged, which only exist in ack-before-log mode.
func (n *Node) Crash() []Entry {
	n.mu.Lock()
	defer n.mu.Unlock()
	var lost []Entry
	for _, doc := range n.sortedDocs() {
		ld := n.docs[doc]
		lost = append(lost, ld.unflushed...)
		ld.wake()
	}
	n.cfg.Metrics.inc(func(m *Metrics) *CounterVec { return m.Lost }, float64(len(lost)), n.ID)
	n.alive = false
	n.docs = map[string]*liveDoc{}
	n.roles = map[string]roleEntry{}
	return lost
}

// Restart brings a crashed node back, empty.
func (n *Node) Restart() {
	n.mu.Lock()
	defer n.mu.Unlock()
	n.alive = true
}

// Lease returns the lease the node holds on doc.
func (n *Node) Lease(doc string) (Lease, bool) {
	n.mu.Lock()
	defer n.mu.Unlock()
	if ld, ok := n.docs[doc]; ok {
		return ld.lease, true
	}
	return Lease{}, false
}

// PresenceStats returns the presence counters of doc.
func (n *Node) PresenceStats(doc string) (updates, sent, coalesced int) {
	n.mu.Lock()
	defer n.mu.Unlock()
	if ld, ok := n.docs[doc]; ok {
		return ld.presence.Updates, ld.presence.Sent, ld.presence.Coalesced
	}
	return 0, 0, 0
}

// PresenceBatch returns the last broadcast cursor batch and its sequence.
func (n *Node) PresenceBatch(doc string) ([]Cursor, int) {
	n.mu.Lock()
	defer n.mu.Unlock()
	if ld, ok := n.docs[doc]; ok {
		return append([]Cursor(nil), ld.presenceBatch...), ld.presenceSeq
	}
	return nil, 0
}

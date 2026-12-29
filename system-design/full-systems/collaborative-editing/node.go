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
	"slices"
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
	comments      []Comment // anchored at the current revision
}

type roleKey struct{ doc, user string }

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
	roles      map[roleKey]roleEntry
	rolesSwept time.Time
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
	return &Node{ID: cfg.ID, cfg: cfg, clock: clockOrReal(cfg.Clock), alive: true, docs: map[string]*liveDoc{}, roles: map[roleKey]roleEntry{}}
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
	// First shut out older owners, then read: whatever they still try to
	// write is refused instead of landing behind the state loaded here.
	if err := n.cfg.Store.Fence(doc, lease.Epoch); err != nil {
		return nil, err
	}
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
	// Comments were stored anchored at some revision: move them to now. The
	// log always reaches back that far, because comments are stored again,
	// moved up, before a snapshot lets the log be compacted.
	comments := n.cfg.Store.Comments(doc)
	for i := range comments {
		es, err := n.cfg.Store.ReadFrom(doc, comments[i].Rev)
		if err != nil {
			return nil, fmt.Errorf("comment %d on %s cannot be placed: %w", comments[i].ID, doc, err)
		}
		for _, e := range es {
			comments[i].Pos = TransformIndex(e.Op, comments[i].Pos, true)
		}
		// With ack-before-log the comment may be ahead of the log it lost.
		comments[i].Pos, comments[i].Rev = min(comments[i].Pos, d.Len()), d.Rev()
	}
	n.mu.Lock()
	defer n.mu.Unlock()
	if !n.alive {
		return nil, ErrNodeDown
	}
	// Roles cached when this node owned the document before may be out of
	// date: changes since then were announced to the owner of the time.
	n.dropRoles(doc)
	n.drop(doc) // opened again under a new lease: wake readers of the old copy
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
	key := roleKey{doc, user}
	now := n.clock.Now()
	if e, ok := n.roles[key]; ok && (ttl < 0 || now.Before(e.expires)) {
		return e.role
	}
	r := n.cfg.Store.RoleOf(doc, user)
	if r != RoleNone { // strangers are looked up every time, not remembered
		n.roles[key] = roleEntry{role: r, expires: now.Add(ttl)}
	}
	return r
}

// InvalidateRoles drops cached roles of doc (sharing changed) and the
// cursors of users who may no longer read it. The connect-time-only bug
// (RoleCacheTTL < 0) ignores it.
func (n *Node) InvalidateRoles(doc string) {
	n.mu.Lock()
	defer n.mu.Unlock()
	n.dropRoles(doc)
	if ld, ok := n.docs[doc]; ok && n.cfg.RoleCacheTTL >= 0 {
		ld.presence.RemoveUnless(func(user string) bool { return n.cfg.Store.RoleOf(doc, user).Allows(ActRead) })
		ld.wake() // streams check the role again before they send anything
	}
}

func (n *Node) dropRoles(doc string) {
	if n.cfg.RoleCacheTTL < 0 {
		return
	}
	for k := range n.roles {
		if k.doc == doc {
			delete(n.roles, k)
		}
	}
}

// sweepRoles forgets expired roles, once per TTL.
func (n *Node) sweepRoles(now time.Time) {
	if ttl := n.cfg.RoleCacheTTL; ttl <= 0 || now.Sub(n.rolesSwept) < ttl {
		return
	}
	n.rolesSwept = now
	for k, e := range n.roles {
		if !now.Before(e.expires) {
			delete(n.roles, k)
		}
	}
}

// drop forgets an open document this node no longer owns and wakes its
// waiting readers, so they go and look for the new owner.
func (n *Node) drop(doc string) {
	if ld, ok := n.docs[doc]; ok {
		delete(n.docs, doc)
		ld.wake()
	}
}

// Authorize checks that user may do action on doc.
func (n *Node) Authorize(doc, user string, a Action) error {
	n.mu.Lock()
	defer n.mu.Unlock()
	return Check(n.role(doc, user), a)
}

// writable returns an open document whose lease has not run out in our own
// view. The log's fencing check covers the case where our clock is wrong.
func (n *Node) writable(doc string) (*liveDoc, error) {
	ld, err := n.live(doc)
	if err != nil {
		return nil, err
	}
	if !n.clock.Now().Before(ld.lease.Expires) {
		n.drop(doc)
		return nil, fmt.Errorf("%w: lease on %s expired", ErrNotOwner, doc)
	}
	return ld, nil
}

// Submit accepts one operation from a client.
//
// The node's lock is held until the operation is in the log. That keeps the
// lesson's code short, and it costs nothing while the log is a slice in
// memory. With a real log write of some milliseconds it would let the whole
// server do one write at a time: a real server needs a lock per document and
// group commit (one write for all the operations that are waiting).
func (n *Node) Submit(doc, user, client string, seq, baseRev int, op Op) (Entry, bool, error) {
	n.mu.Lock()
	defer n.mu.Unlock()
	return n.submit(doc, user, client, seq, baseRev, op)
}

func (n *Node) submit(doc, user, client string, seq, baseRev int, op Op) (Entry, bool, error) {
	now := n.clock.Now()
	ld, err := n.live(doc)
	if err != nil {
		return Entry{}, false, err
	}
	if err := Check(n.role(doc, user), ActEdit); err != nil {
		n.cfg.Metrics.inc(func(m *Metrics) *CounterVec { return m.Ops }, 1, "forbidden")
		return Entry{}, false, err
	}
	if ld, err = n.writable(doc); err != nil {
		return Entry{}, false, err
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
			n.drop(doc) // someone else owns it now
		case errors.Is(err, ErrStoreDown):
			outcome = "log_unavailable"
		case errors.Is(err, ErrBadOp):
			outcome = "bad_op"
		case errors.Is(err, ErrSeqReused):
			outcome = "seq_reused"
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
	ld.presence.Transform(e.Op, user, client)
	for i := range ld.comments {
		ld.comments[i].Pos = TransformIndex(e.Op, ld.comments[i].Pos, true)
		ld.comments[i].Rev = e.Rev
	}
	ld.wake()
	n.maybeSnapshot(doc, ld)
	n.cfg.Metrics.inc(func(m *Metrics) *CounterVec { return m.Ops }, 1, "applied")
	n.cfg.Metrics.observeOp(n.clock.Now().Sub(now).Seconds())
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
	// Store the comments anchored at the snapshot before the log they would
	// need to be moved forward is compacted away.
	if err := n.cfg.Store.PutComments(doc, ld.lease.Epoch, ld.comments); err != nil {
		return
	}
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
		pos = TransformIndex(e.Op, pos, e.User == user && e.Client == client)
	}
	pos = max(0, min(pos, ld.doc.Len()))
	now := n.clock.Now()
	sent := ld.presence.Update(client, user, pos, now)
	c := Cursor{Client: client, User: user, Pos: pos, At: now}
	if sent {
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
	return ld.presence.All(), ld.presence.Seq, nil
}

// AddComment anchors a comment at pos in revision rev (commenter or above).
// The anchor sticks to the character after it: text typed exactly at the
// anchor goes before it, so a comment on a word stays on that word.
func (n *Node) AddComment(doc, user string, rev, pos int, text string) (Comment, error) {
	n.mu.Lock()
	defer n.mu.Unlock()
	ld, err := n.writable(doc)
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
	// Durable first, like an operation: only then does anybody see it.
	all := append(slices.Clip(ld.comments), c)
	if err := n.cfg.Store.PutComments(doc, ld.lease.Epoch, all); err != nil {
		return Comment{}, err
	}
	ld.comments = all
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
// as a new operation by user (history is never rewritten, and edits made at
// the same time are transformed past it like past any other op). The
// difference is taken and committed under one lock, so two restores at once
// cannot both insert the old text. The entry has no client id: it is made
// here and never resent, so it must not take part in the de-duplication of
// client operations.
func (n *Node) Restore(doc, user string, rev int) (Entry, error) {
	old, err := n.cfg.Store.TextAt(doc, rev)
	if err != nil {
		return Entry{}, err
	}
	n.mu.Lock()
	defer n.mu.Unlock()
	ld, err := n.live(doc)
	if err != nil {
		return Entry{}, err
	}
	e, _, err := n.submit(doc, user, "", 0, ld.doc.Rev(), Diff(ld.doc.Runes(), []rune(old)))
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
	n.sweepRoles(now)
	var lost []string
	for _, doc := range n.sortedDocs() {
		ld := n.docs[doc]
		l, err := n.cfg.Leases.Renew(doc, n.ID, ld.lease.Epoch)
		if err != nil {
			lost = append(lost, doc)
			n.drop(doc)
			continue
		}
		ld.lease = l
		if n.cfg.Publish != nil && ld.lastPublished != ld.doc.Rev() {
			n.cfg.Publish(doc, ld.doc.Rev(), ld.doc.Text(), now)
			ld.lastPublished = ld.doc.Rev()
		}
		ld.presence.Expire(now)
		if len(ld.presence.Flush(now)) > 0 {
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

// Close gives a document up on purpose (rebalancing): flush, snapshot (with
// the comments anchored at it), release the lease. The next request opens it
// on its new owner.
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
	// If the store refuses (we are fenced), the new owner has all it needs
	// in the log and the older snapshot, so the document is given up anyway.
	if err := n.cfg.Store.PutComments(doc, ld.lease.Epoch, ld.comments); err == nil {
		_ = n.cfg.Store.SaveSnapshot(doc, ld.lease.Epoch, ld.doc.Snapshot(n.clock.Now()))
	}
	n.cfg.Leases.Release(doc, n.ID, ld.lease.Epoch)
	n.drop(doc)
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
	n.roles = map[roleKey]roleEntry{}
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

// PresenceSince returns the cursors broadcast after presence sequence number
// after, and the current number. If the count started again (the document was
// opened again), everything counts as new.
func (n *Node) PresenceSince(doc string, after int) ([]Cursor, int) {
	n.mu.Lock()
	defer n.mu.Unlock()
	ld, ok := n.docs[doc]
	if !ok {
		return nil, after
	}
	if after > ld.presence.Seq {
		after = 0
	}
	return ld.presence.Since(after), ld.presence.Seq
}

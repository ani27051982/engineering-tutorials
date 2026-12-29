// The server side of OT: one Document per open file, owned by exactly one
// document server. The owner is the single point that orders operations:
// each accepted operation gets the next revision number, so every client
// sees the same sequence and only TP1 is needed.
//
// A client sends (client id, seq, base revision, op). The server rebases the
// op past every operation committed since that base revision, applies it,
// and appends it to the history. Submit takes a persist callback that runs
// BEFORE the in-memory commit: a document server writes the entry to the
// durable op log there, so an operation is never acknowledged (or visible)
// before it is durable. The lost-op bug in this lesson is exactly what
// happens when that order is reversed.
//
// Author: Animesh Kumar Dubey
package collab

import (
	"errors"
	"fmt"
	"maps"
	"slices"
	"time"
)

// Entry is one committed operation: the unit of the op log.
type Entry struct {
	Rev    int       `json:"rev"`
	Client string    `json:"client"`
	Seq    int       `json:"seq"`
	User   string    `json:"user,omitempty"`
	Op     Op        `json:"op"`
	Len    int       `json:"len"` // document length after this op
	At     time.Time `json:"-"`
}

var (
	// ErrTooOld means the client's base revision is older than the history
	// the server still keeps (compacted): it cannot be rebased, so the client
	// must reload the document.
	ErrTooOld = errors.New("base revision is older than the kept history")
	// ErrFuture means the client claims a revision the server never had,
	// which happens after acknowledged operations were lost in a crash.
	ErrFuture = errors.New("base revision is newer than the document")
	// ErrSeqReused means a (client, seq) the server has already committed
	// came back with a different edit: a page that was reloaded kept its
	// client id and started counting at 1 again, or two sessions share one
	// id. Answering "duplicate, all fine" would throw that edit away.
	ErrSeqReused = errors.New("sequence number already used for another edit")
)

// SeenKey is who a de-duplication entry belongs to. The user is part of it,
// so nobody can use up another user's sequence numbers by sending that
// user's client id (every reader of the stream can see it).
type SeenKey struct{ User, Client string }

// Seen is a client's latest committed operation.
type Seen struct{ Seq, Rev int }

// Document is the authoritative copy of one document.
type Document struct {
	ID   string
	rev  int
	text []rune
	base int     // revision before hist[0]
	hist []Entry // hist[i].Rev == base+i+1
	seen map[SeenKey]Seen

	// Transforms counts Transform calls made by Submit (server CPU work).
	Transforms int
}

// NewDocument creates a document at revision rev with the given text.
func NewDocument(id string, rev int, text string) *Document {
	return &Document{ID: id, rev: rev, text: []rune(text), base: rev, seen: map[SeenKey]Seen{}}
}

// LoadDocument rebuilds a document from a snapshot and the tail of the op
// log after it (entries must start at snapshot rev + 1). The de-duplication
// table is rebuilt from the tail, so a client resending an operation that
// was logged before a crash gets its old revision back instead of a second
// copy of its edit.
func LoadDocument(id string, snap Snapshot, tail []Entry) (*Document, error) {
	return LoadDocumentWithHistory(id, snap, nil, tail)
}

// LoadDocumentWithHistory also keeps the log entries just before the
// snapshot (before must end at snap.Rev) as history, so a client whose
// base revision is a little older than the snapshot can still be rebased
// after a failover or a move, instead of being told to reload.
func LoadDocumentWithHistory(id string, snap Snapshot, before, tail []Entry) (*Document, error) {
	d := NewDocument(id, snap.Rev, snap.Text)
	if n := len(before); n > 0 {
		if before[n-1].Rev != snap.Rev {
			return nil, fmt.Errorf("history before the snapshot of %s ends at %d, snapshot is %d", id, before[n-1].Rev, snap.Rev)
		}
		d.hist = append([]Entry(nil), before...)
		d.base = snap.Rev - n
	}
	for k, v := range snap.Seen {
		d.seen[k] = v
	}
	for _, e := range tail {
		if e.Rev != d.rev+1 {
			return nil, fmt.Errorf("log gap loading %s: have %d, next entry %d", id, d.rev, e.Rev)
		}
		if err := d.commit(e); err != nil {
			return nil, err
		}
	}
	return d, nil
}

// Rev returns the current revision.
func (d *Document) Rev() int { return d.rev }

// Text returns the current text.
func (d *Document) Text() string { return string(d.text) }

// Runes returns the current text as code points (do not modify).
func (d *Document) Runes() []rune { return d.text }

// Len returns the current length in code points.
func (d *Document) Len() int { return len(d.text) }

// HistoryStart is the oldest base revision Submit can still rebase from.
func (d *Document) HistoryStart() int { return d.base }

// Since returns the committed entries after revision rev.
func (d *Document) Since(rev int) ([]Entry, error) {
	if rev < d.base {
		return nil, ErrTooOld
	}
	if rev > d.rev {
		return nil, ErrFuture
	}
	return append([]Entry(nil), d.hist[rev-d.base:]...), nil
}

// resent answers a (user, client, seq) that is not new. A resend of the
// operation the server has committed gets that operation's revision and
// dup = true. Anything else is refused with ErrSeqReused, because calling a
// new edit a duplicate would lose it silently.
//
// The two can be told apart without storing anything extra:
//
//   - A resend is always based on a revision before the one it became: a
//     client that has seen its own operation come back does not send it
//     again.
//   - The client may have rebased the operation in the meantime (see
//     Client.Pending), so the bytes can differ. But client and server
//     transform the same way, so rebasing the resend up to the committed
//     revision gives exactly the operation in the log.
//
// If the log entry is no longer kept, the client's latest operation is taken
// for a resend (its base is old enough), and an older one is refused: a
// client has one operation in flight, so nobody waits for that answer. That
// is the one case where a session that reuses a client id can still lose an
// edit without being told, so every session needs a new id.
func (d *Document) resent(client, user string, seq, baseRev int, op Op, last Seen) (Entry, bool, error) {
	reused := func(rev int) error {
		return fmt.Errorf("%w: client %q, seq %d became revision %d; a new session needs a new client id", ErrSeqReused, client, seq, rev)
	}
	rev, found := last.Rev, false
	for i := len(d.hist) - 1; i >= 0 && !found; i-- {
		if h := d.hist[i]; h.User == user && h.Client == client && h.Seq == seq {
			rev, found = h.Rev, true
		}
	}
	if baseRev >= rev || (!found && seq < last.Seq) {
		return Entry{}, false, reused(rev)
	}
	if found && baseRev >= d.base {
		for _, h := range d.hist[baseRev-d.base : rev-1-d.base] {
			var err error
			if op, _, err = Transform(op, h.Op); err != nil {
				return Entry{}, false, reused(rev)
			}
			d.Transforms++
		}
		if !slices.Equal(op, d.hist[rev-1-d.base].Op) {
			return Entry{}, false, reused(rev)
		}
	}
	return Entry{Rev: rev, Client: client, Seq: seq, User: user}, true, nil
}

// Submit rebases op (made at baseRev by client) onto the current revision,
// calls persist with the resulting entry, and commits it only if persist
// succeeds. An operation that cannot be applied is refused before persist:
// one bad entry in the log would make the document impossible to load.
//
// A resend of (user, client, seq) returns the earlier entry's revision with
// dup = true and changes nothing; the same number with another edit is
// ErrSeqReused.
func (d *Document) Submit(client, user string, seq, baseRev int, op Op, at time.Time, persist func(Entry) error) (e Entry, dup bool, err error) {
	if s, ok := d.seen[SeenKey{user, client}]; ok && client != "" && seq <= s.Seq {
		return d.resent(client, user, seq, baseRev, op, s)
	}
	if baseRev < d.base {
		return Entry{}, false, fmt.Errorf("%w: base %d, history starts at %d", ErrTooOld, baseRev, d.base)
	}
	if baseRev > d.rev {
		return Entry{}, false, fmt.Errorf("%w: base %d, document at %d", ErrFuture, baseRev, d.rev)
	}
	for _, h := range d.hist[baseRev-d.base:] {
		if op, _, err = Transform(op, h.Op); err != nil {
			return Entry{}, false, err
		}
		d.Transforms++
	}
	text, err := ApplyRunes(d.text, op)
	if err != nil {
		return Entry{}, false, err
	}
	if len(text) > MaxDocLen {
		return Entry{}, false, fmt.Errorf("%w: the document would grow past %d code points", ErrBadOp, MaxDocLen)
	}
	e = Entry{Rev: d.rev + 1, Client: client, Seq: seq, User: user, Op: op, Len: len(text), At: at}
	if persist != nil {
		if err := persist(e); err != nil {
			return Entry{}, false, err
		}
	}
	d.apply(e, text)
	return e, false, nil
}

func (d *Document) commit(e Entry) error {
	text, err := ApplyRunes(d.text, e.Op)
	if err != nil {
		return err
	}
	d.apply(e, text)
	return nil
}

// apply installs a logged entry whose resulting text is known.
func (d *Document) apply(e Entry, text []rune) {
	d.text = text
	d.rev = e.Rev
	d.hist = append(d.hist, e)
	if e.Client != "" {
		d.seen[SeenKey{e.User, e.Client}] = Seen{Seq: e.Seq, Rev: e.Rev}
	}
}

// Snapshot returns the current state as a snapshot, de-duplication table
// included (otherwise a resend after a crash of an operation older than the
// snapshot would be applied twice).
func (d *Document) Snapshot(at time.Time) Snapshot {
	return Snapshot{Rev: d.rev, Text: string(d.text), At: at, Seen: maps.Clone(d.seen)}
}

// TrimHistory forgets in-memory history up to revision keepFrom (clients
// whose base revision is older then get ErrTooOld and must reload). The
// de-duplication table is kept.
func (d *Document) TrimHistory(keepFrom int) {
	if keepFrom <= d.base {
		return
	}
	if keepFrom > d.rev {
		keepFrom = d.rev
	}
	d.hist = append([]Entry(nil), d.hist[keepFrom-d.base:]...)
	d.base = keepFrom
}

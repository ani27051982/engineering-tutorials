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
)

type lastSeen struct{ seq, rev int }

// Document is the authoritative copy of one document.
type Document struct {
	ID   string
	rev  int
	text []rune
	base int     // revision before hist[0]
	hist []Entry // hist[i].Rev == base+i+1
	seen map[string]lastSeen

	// Transforms counts Transform calls made by Submit (server CPU work).
	Transforms int
}

// NewDocument creates a document at revision rev with the given text.
func NewDocument(id string, rev int, text string) *Document {
	return &Document{ID: id, rev: rev, text: []rune(text), base: rev, seen: map[string]lastSeen{}}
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
	for c, v := range snap.Seen {
		d.seen[c] = lastSeen{seq: v[0], rev: v[1]}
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

// LenAt returns the document length at revision rev (rev must be kept).
func (d *Document) LenAt(rev int) int {
	if rev == d.rev {
		return len(d.text)
	}
	if rev > d.base {
		return d.hist[rev-d.base-1].Len
	}
	// rev == base: undo the lengths of everything after it.
	n := len(d.text)
	for i := len(d.hist) - 1; i >= 0; i-- {
		n += d.hist[i].Op.BaseLen() - d.hist[i].Op.TargetLen()
	}
	return n
}

// Submit rebases op (made at baseRev by client) onto the current revision,
// calls persist with the resulting entry, and commits it only if persist
// succeeds. A repeated (client, seq) returns the earlier entry's revision
// with dup = true and changes nothing.
func (d *Document) Submit(client, user string, seq, baseRev int, op Op, at time.Time, persist func(Entry) error) (e Entry, dup bool, err error) {
	if s, ok := d.seen[client]; ok && seq <= s.seq {
		return Entry{Rev: s.rev, Client: client, Seq: seq}, true, nil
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
	if op.BaseLen() != len(d.text) {
		return Entry{}, false, fmt.Errorf("%w: op base length %d, document length %d", ErrBadOp, op.BaseLen(), len(d.text))
	}
	e = Entry{Rev: d.rev + 1, Client: client, Seq: seq, User: user, Op: op, Len: op.TargetLen(), At: at}
	if persist != nil {
		if err := persist(e); err != nil {
			return Entry{}, false, err
		}
	}
	return e, false, d.commit(e)
}

func (d *Document) commit(e Entry) error {
	text, err := ApplyRunes(d.text, e.Op)
	if err != nil {
		return err
	}
	d.text = text
	d.rev = e.Rev
	d.hist = append(d.hist, e)
	if e.Client != "" {
		d.seen[e.Client] = lastSeen{seq: e.Seq, rev: e.Rev}
	}
	return nil
}

// Snapshot returns the current state as a snapshot, de-duplication table
// included (otherwise a resend after a crash of an operation older than the
// snapshot would be applied twice).
func (d *Document) Snapshot(at time.Time) Snapshot {
	seen := make(map[string][2]int, len(d.seen))
	for c, v := range d.seen {
		seen[c] = [2]int{v.seq, v.rev}
	}
	return Snapshot{Rev: d.rev, Text: string(d.text), At: at, Seen: seen}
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

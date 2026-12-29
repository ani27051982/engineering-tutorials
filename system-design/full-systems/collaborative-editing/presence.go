// Presence: who is in the document and where their cursor is.
//
// Cursors move far more often than text changes (every arrow key, every
// click, every selection drag), and each move would go to every other
// participant. With 500 editors moving at 10 Hz that is 500 x 10 x 499
// = 2.5 million messages per second for one document. So presence is
// throttled and batched: a client's cursor is broadcast at most once per
// interval, later moves inside the interval overwrite the pending value
// (only the latest position matters), and the pending values go out
// together on the next tick. Presence is ephemeral: it is never logged,
// and a crash just loses it until clients send it again. For the same
// reason nobody has to sign off: a client repeats its cursor every few
// seconds, and a cursor that is not refreshed for CursorTTL is forgotten,
// by the server and by every client that shows it.
//
// Author: Animesh Kumar Dubey
package collab

import (
	"sort"
	"time"
)

const (
	// CursorTTL is how long a cursor lives without a refresh.
	CursorTTL = 30 * time.Second
	// MaxCursorsPerUser bounds the cursors (open tabs and devices) one user
	// has in a document. Every edit moves every cursor, so a client that
	// invents new ids must not be able to add them without end.
	MaxCursorsPerUser = 10
)

// Cursor is one participant's caret.
type Cursor struct {
	Client string    `json:"client"`
	User   string    `json:"user"`
	Pos    int       `json:"pos"`
	At     time.Time `json:"-"`
}

// cursorKey names a cursor. The user is part of it, so sending somebody
// else's client id does not take over their cursor.
type cursorKey struct{ user, client string }

type presenceState struct {
	cur      Cursor
	seq      int // Seq when it was last broadcast
	lastSent time.Time
	sentOnce bool
	dirty    bool
}

// Presence tracks cursors of one document and throttles their broadcast.
type Presence struct {
	interval time.Duration
	cursors  map[cursorKey]*presenceState

	// Seq grows with every broadcast (one cursor, or one tick batch). A
	// stream remembers the Seq it has seen and asks for what came after it.
	Seq int

	// Updates counts cursor moves received, Sent the cursor broadcasts made
	// (immediate or in a tick batch), Coalesced the moves that were not
	// broadcast on their own (sent later in a batch or overwritten first).
	Updates, Sent, Coalesced int
}

// NewPresence creates a presence tracker that broadcasts each client's
// cursor at most once per interval.
func NewPresence(interval time.Duration) *Presence {
	return &Presence{interval: interval, cursors: map[cursorKey]*presenceState{}}
}

// Update records a cursor move. It returns true if the move should be
// broadcast now, false if it was coalesced into the next tick.
func (p *Presence) Update(client, user string, pos int, now time.Time) bool {
	p.Updates++
	k := cursorKey{user, client}
	s, ok := p.cursors[k]
	if !ok {
		p.makeRoom(user)
		s = &presenceState{}
		p.cursors[k] = s
	}
	s.cur = Cursor{Client: client, User: user, Pos: pos, At: now}
	if !s.sentOnce || now.Sub(s.lastSent) >= p.interval {
		s.lastSent, s.sentOnce, s.dirty = now, true, false
		p.Seq++
		s.seq = p.Seq
		p.Sent++
		return true
	}
	p.Coalesced++
	s.dirty = true
	return false
}

// makeRoom drops the user's least recently refreshed cursor when the user
// already has MaxCursorsPerUser.
func (p *Presence) makeRoom(user string) {
	n := 0
	var oldest cursorKey
	for k, s := range p.cursors {
		if k.user != user {
			continue
		}
		n++
		if n == 1 || s.cur.At.Before(p.cursors[oldest].cur.At) ||
			(s.cur.At.Equal(p.cursors[oldest].cur.At) && k.client < oldest.client) {
			oldest = k
		}
	}
	if n >= MaxCursorsPerUser {
		delete(p.cursors, oldest)
	}
}

// Expire forgets the cursors that were not refreshed for CursorTTL.
func (p *Presence) Expire(now time.Time) {
	for k, s := range p.cursors {
		if now.Sub(s.cur.At) >= CursorTTL {
			delete(p.cursors, k)
		}
	}
}

// Since returns the cursors broadcast after sequence number seq, sorted, at
// their latest position (0: every cursor broadcast so far).
func (p *Presence) Since(seq int) []Cursor {
	var out []Cursor
	for _, s := range p.cursors {
		if s.seq > seq {
			out = append(out, s.cur)
		}
	}
	sortCursors(out)
	return out
}

// Flush returns the pending cursors whose interval has passed (one batch
// for the tick) and marks them sent.
func (p *Presence) Flush(now time.Time) []Cursor {
	var out []Cursor
	for _, s := range p.cursors {
		if s.dirty && now.Sub(s.lastSent) >= p.interval {
			if len(out) == 0 {
				p.Seq++
			}
			s.dirty, s.lastSent, s.seq = false, now, p.Seq
			p.Sent++
			out = append(out, s.cur)
		}
	}
	sortCursors(out)
	return out
}

// Transform moves every cursor through a committed operation. Text the
// author inserts at its own caret pushes that caret right; text someone
// else inserts at my caret does not move mine.
func (p *Presence) Transform(op Op, user, client string) {
	author := cursorKey{user, client}
	for k, s := range p.cursors {
		s.cur.Pos = TransformIndex(op, s.cur.Pos, k == author)
	}
}

// RemoveUnless drops the cursors of every user for whom keep is false
// (somebody lost access to the document).
func (p *Presence) RemoveUnless(keep func(user string) bool) {
	for k := range p.cursors {
		if !keep(k.user) {
			delete(p.cursors, k)
		}
	}
}

// All returns the current cursors, sorted by client, then user.
func (p *Presence) All() []Cursor {
	out := make([]Cursor, 0, len(p.cursors))
	for _, s := range p.cursors {
		out = append(out, s.cur)
	}
	sortCursors(out)
	return out
}

func sortCursors(cs []Cursor) {
	sort.Slice(cs, func(i, j int) bool {
		if cs[i].Client != cs[j].Client {
			return cs[i].Client < cs[j].Client
		}
		return cs[i].User < cs[j].User
	})
}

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
// and a crash just loses it until clients send it again.
//
// Author: Animesh Kumar Dubey
package collab

import (
	"sort"
	"time"
)

// Cursor is one participant's caret.
type Cursor struct {
	Client string    `json:"client"`
	User   string    `json:"user"`
	Pos    int       `json:"pos"`
	At     time.Time `json:"-"`
}

type presenceState struct {
	cur      Cursor
	lastSent time.Time
	sentOnce bool
	dirty    bool
}

// Presence tracks cursors of one document and throttles their broadcast.
type Presence struct {
	interval time.Duration
	cursors  map[string]*presenceState

	// Updates counts cursor moves received, Sent the cursor broadcasts made
	// (immediate or in a tick batch), Coalesced the moves that were not
	// broadcast on their own (sent later in a batch or overwritten first).
	Updates, Sent, Coalesced int
}

// NewPresence creates a presence tracker that broadcasts each client's
// cursor at most once per interval.
func NewPresence(interval time.Duration) *Presence {
	return &Presence{interval: interval, cursors: map[string]*presenceState{}}
}

// Update records a cursor move. It returns true if the move should be
// broadcast now, false if it was coalesced into the next tick.
func (p *Presence) Update(client, user string, pos int, now time.Time) bool {
	p.Updates++
	s, ok := p.cursors[client]
	if !ok {
		s = &presenceState{}
		p.cursors[client] = s
	}
	s.cur = Cursor{Client: client, User: user, Pos: pos, At: now}
	if !s.sentOnce || now.Sub(s.lastSent) >= p.interval {
		s.lastSent, s.sentOnce, s.dirty = now, true, false
		p.Sent++
		return true
	}
	p.Coalesced++
	s.dirty = true
	return false
}

// Flush returns the pending cursors whose interval has passed (one batch
// for the tick) and marks them sent.
func (p *Presence) Flush(now time.Time) []Cursor {
	var out []Cursor
	for _, s := range p.cursors {
		if s.dirty && now.Sub(s.lastSent) >= p.interval {
			s.dirty, s.lastSent = false, now
			p.Sent++
			out = append(out, s.cur)
		}
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Client < out[j].Client })
	return out
}

// Transform moves every cursor through a committed operation. Text the
// author inserts at its own caret pushes that caret right; text someone
// else inserts at my caret does not move mine.
func (p *Presence) Transform(op Op, author string) {
	for c, s := range p.cursors {
		s.cur.Pos = TransformIndex(op, s.cur.Pos, c == author)
	}
}

// Remove drops a participant.
func (p *Presence) Remove(client string) { delete(p.cursors, client) }

// All returns the current cursors, sorted by client.
func (p *Presence) All() []Cursor {
	out := make([]Cursor, 0, len(p.cursors))
	for _, s := range p.cursors {
		out = append(out, s.cur)
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Client < out[j].Client })
	return out
}

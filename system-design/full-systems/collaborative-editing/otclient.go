// The OT client: the Jupiter / ot.js state machine that lets a user type
// without waiting for the server, plus per-user undo.
//
// A client has at most one operation in flight. While it waits for the
// acknowledgement, new keystrokes are composed into one buffered operation,
// so a slow network means fewer, larger operations instead of a queue.
//
//	Synchronized --local op--> AwaitingConfirm(outstanding)
//	AwaitingConfirm --local op--> AwaitingWithBuffer(outstanding, buffer)
//	AwaitingWithBuffer --local op--> buffer = compose(buffer, op)
//	AwaitingConfirm --ack--> Synchronized
//	AwaitingWithBuffer --ack--> send buffer, AwaitingConfirm(buffer)
//	any state --server op--> transform it past outstanding and buffer, apply
//
// The server numbers operations (revisions). The client reads the server's
// ordered stream; its own operation coming back in that stream is the
// acknowledgement, so it never processes an ack out of order.
//
// Author: Animesh Kumar Dubey
package collab

import (
	"errors"
	"fmt"
	"slices"
)

// ClientState is where the client is in the state machine.
type ClientState string

const (
	Synchronized       ClientState = "synchronized"
	AwaitingConfirm    ClientState = "awaiting-confirm"
	AwaitingWithBuffer ClientState = "awaiting-with-buffer"
)

// Outgoing is an operation the client must send to the server.
type Outgoing struct {
	Client  string `json:"client"`
	Seq     int    `json:"seq"`
	BaseRev int    `json:"rev"`
	Op      Op     `json:"op"`
}

// Client is one editor's replica of a document.
type Client struct {
	ID   string
	Rev  int    // last server revision applied
	Text []rune // what this user sees

	// base is the server's text at Rev (Text minus what is not yet
	// acknowledged). Only Rebase needs it.
	base []rune

	// User is who the client belongs to. Client ids are unique per user, not
	// across users, so ReceiveEntry needs it to know its own operations.
	User string

	outstanding, buffer Op
	waiting, buffered   bool
	seq                 int // seq of the outstanding operation
	committed           int // the outstanding operation's revision, once the server has named it

	undo, redo []Op // inverses, top of stack last

	// UndoLimit bounds the undo stack (NewClient sets 100; 0 turns undo
	// off). Every remote operation is transformed through the whole stack,
	// so an unbounded stack makes each remote edit slower for the rest of
	// the session.
	UndoLimit int

	// Transforms counts calls to Transform (outstanding, buffer, undo stack).
	Transforms int
}

// ErrRevisionGap means a server operation arrived out of order.
var ErrRevisionGap = errors.New("server revision gap")

// NewClient starts a client from a document snapshot.
func NewClient(id string, rev int, text string) *Client {
	return &Client{ID: id, Rev: rev, Text: []rune(text), base: []rune(text), UndoLimit: 100}
}

// State returns the state machine's state.
func (c *Client) State() ClientState {
	switch {
	case c.buffered:
		return AwaitingWithBuffer
	case c.waiting:
		return AwaitingConfirm
	}
	return Synchronized
}

// Local applies the user's own edit at once (optimistic) and returns the
// operation to send, or nil if the client is waiting for an ack and the
// edit went into the buffer.
func (c *Client) Local(op Op) (*Outgoing, error) {
	return c.local(op, true)
}

func (c *Client) local(op Op, recordUndo bool) (*Outgoing, error) {
	inv, err := Invert(op, c.Text)
	if err != nil {
		return nil, err
	}
	text, err := ApplyRunes(c.Text, op)
	if err != nil {
		return nil, err
	}
	c.Text = text
	if recordUndo && c.UndoLimit > 0 {
		c.undo = append(c.undo, inv)
		if len(c.undo) > c.UndoLimit {
			c.undo = c.undo[len(c.undo)-c.UndoLimit:]
		}
		c.redo = nil
	}
	switch {
	case !c.waiting:
		c.waiting, c.outstanding = true, op
		c.seq++
		return &Outgoing{Client: c.ID, Seq: c.seq, BaseRev: c.Rev, Op: op}, nil
	case !c.buffered:
		c.buffered, c.buffer = true, op
	default:
		if c.buffer, err = Compose(c.buffer, op); err != nil {
			return nil, err
		}
	}
	return nil, nil
}

// Committed records the server's answer to a submit: operation seq is in the
// log as revision rev (a new commit or a recognised resend, "dup": true).
// The client still waits for the operation in the stream before it goes on.
// Rebase needs to know: if the history is compacted before the client has
// read that far, the operation is already part of the server's text and must
// not be sent again.
func (c *Client) Committed(seq, rev int) {
	if c.waiting && seq == c.seq {
		c.committed = rev
	}
}

// ReceiveEntry processes the next entry of the stream. It is the client's
// own only if the user matches too.
func (c *Client) ReceiveEntry(e Entry) (*Outgoing, error) {
	author := e.Client
	if e.User != c.User {
		author = ""
	}
	return c.Receive(e.Rev, author, e.Seq, e.Op)
}

// Receive processes the next operation of the server's ordered stream. If it
// is the client's own outstanding operation it is the acknowledgement, and
// the buffer (if any) is returned to send next.
func (c *Client) Receive(rev int, author string, seq int, op Op) (*Outgoing, error) {
	if rev != c.Rev+1 {
		return nil, fmt.Errorf("%w: have %d, got %d", ErrRevisionGap, c.Rev, rev)
	}
	if author == c.ID && c.waiting && seq == c.seq {
		// By now outstanding has been rebased past everything the server
		// ordered before it: it is exactly the server's version of it. If it
		// is not, this is an operation of another session that used the same
		// client id (a page that was reloaded and kept its id). Taking it for
		// our own would put this client on another text than the server.
		base, err := ApplyRunes(c.base, c.outstanding)
		if err != nil {
			return nil, err
		}
		if theirs, err := ApplyRunes(c.base, op); err != nil || !slices.Equal(base, theirs) {
			return nil, fmt.Errorf("%w: client %q, seq %d is another session's edit; start a new session with a new client id", ErrSeqReused, c.ID, seq)
		}
		c.base, c.Rev = base, rev
		return c.ack(), nil
	}
	base, err := ApplyRunes(c.base, op)
	if err != nil {
		return nil, err
	}
	if err := c.applyServer(op); err != nil {
		return nil, err
	}
	c.base = base
	c.Rev = rev
	return nil, nil
}

func (c *Client) ack() *Outgoing {
	c.committed = 0
	if !c.buffered {
		c.waiting, c.outstanding = false, nil
		return nil
	}
	c.outstanding, c.buffer, c.buffered = c.buffer, nil, false
	c.seq++
	return &Outgoing{Client: c.ID, Seq: c.seq, BaseRev: c.Rev, Op: c.outstanding}
}

// applyServer rebases a remote operation past what this client has not had
// acknowledged yet, applies it, and rebases the undo and redo stacks.
func (c *Client) applyServer(op Op) error {
	var err error
	if c.waiting {
		if c.outstanding, op, err = Transform(c.outstanding, op); err != nil {
			return err
		}
		c.Transforms++
	}
	if c.buffered {
		if c.buffer, op, err = Transform(c.buffer, op); err != nil {
			return err
		}
		c.Transforms++
	}
	text, err := ApplyRunes(c.Text, op)
	if err != nil {
		return err
	}
	c.Text = text
	if c.undo, err = c.transformStack(c.undo, op); err != nil {
		return err
	}
	c.redo, err = c.transformStack(c.redo, op)
	return err
}

// transformStack rebases a stack of inverses past a remote operation, top
// first: the top entry applies to the current text, the remote operation
// comes out of each step rebased onto the text below it. Entries that
// become no-ops (the remote edit removed everything they would restore) are
// dropped.
func (c *Client) transformStack(stack []Op, remote Op) ([]Op, error) {
	out := make([]Op, 0, len(stack))
	for i := len(stack) - 1; i >= 0; i-- {
		u, r, err := Transform(stack[i], remote)
		if err != nil {
			return nil, err
		}
		c.Transforms++
		if !u.IsNoop() {
			out = append(out, u)
		}
		remote = r
	}
	for i, j := 0, len(out)-1; i < j; i, j = i+1, j-1 {
		out[i], out[j] = out[j], out[i]
	}
	return out, nil
}

// Pending returns the operation to resend after a reconnect: the
// outstanding operation, already rebased onto c.Rev. The server
// de-duplicates by (client, seq), so a resend of an operation that was
// written to the log before a crash is not applied twice.
func (c *Client) Pending() *Outgoing {
	if !c.waiting {
		return nil
	}
	return &Outgoing{Client: c.ID, Seq: c.seq, BaseRev: c.Rev, Op: c.outstanding}
}

// Rebase is the way back after a long time offline, when the server has
// compacted the history the client's base revision needs (410 Gone). The
// server sends its current revision and text instead; the client turns the
// difference between its base text and that text into one operation (a
// diff, so the remote edits' intention is approximated by a minimal edit
// script) and transforms its unacknowledged work past it. Nothing typed
// offline is lost. The undo history is dropped because it was relative to
// a text that no longer exists.
//
// Resend the outstanding operation (Pending) before calling Rebase, and
// report a 200 with Committed. There are two cases:
//
//   - The resend answered 410: the server's de-duplication check runs before
//     its too-old check, so the operation was never applied. All the work is
//     sent again as one operation with the old sequence number.
//   - The resend answered 200 and only reading the stream answers 410 (the
//     operation was logged, its first answer was lost): the operation is part
//     of the server's text already. Only the buffer is sent, with the next
//     sequence number.
//
// Answers to requests sent before the Rebase no longer matter: ignore them.
func (c *Client) Rebase(rev int, server string) (*Outgoing, error) {
	if c.committed > 0 && rev >= c.committed {
		base, err := ApplyRunes(c.base, c.outstanding)
		if err != nil {
			return nil, err
		}
		// Text after the ack: nothing in flight, the buffer still to send.
		c.base, c.outstanding, c.waiting = base, c.buffer, c.buffered
		if c.buffered {
			c.seq++
		}
		c.buffer, c.buffered = nil, false
	}
	c.committed = 0
	srv := []rune(server)
	remote := Diff(c.base, srv)
	var mine Op
	var err error
	switch {
	case c.buffered:
		if mine, err = Compose(c.outstanding, c.buffer); err != nil {
			return nil, err
		}
	case c.waiting:
		mine = c.outstanding
	}
	c.Rev, c.base, c.undo, c.redo = rev, srv, nil, nil
	c.buffer, c.buffered = nil, false
	if mine == nil || mine.IsNoop() {
		c.Text, c.waiting, c.outstanding = append([]rune(nil), srv...), false, nil
		return nil, nil
	}
	mine, _, err = Transform(mine, remote)
	if err != nil {
		return nil, err
	}
	c.Transforms++
	if c.Text, err = ApplyRunes(srv, mine); err != nil {
		return nil, err
	}
	c.waiting, c.outstanding = true, mine
	return &Outgoing{Client: c.ID, Seq: c.seq, BaseRev: rev, Op: mine}, nil
}

// CanUndo reports whether this user has something to undo.
func (c *Client) CanUndo() bool { return len(c.undo) > 0 }

// Undo reverts this user's most recent edit that is still undoable, and
// only that user's edit: other users' later edits stay. The inverse was
// rebased past every edit that arrived since, so it hits the right text.
func (c *Client) Undo() (*Outgoing, error) {
	if len(c.undo) == 0 {
		return nil, nil
	}
	u := c.undo[len(c.undo)-1]
	c.undo = c.undo[:len(c.undo)-1]
	inv, err := Invert(u, c.Text)
	if err != nil {
		return nil, err
	}
	out, err := c.local(u, false)
	if err != nil {
		return nil, err
	}
	c.redo = append(c.redo, inv)
	return out, nil
}

// Redo re-applies the last undone edit.
func (c *Client) Redo() (*Outgoing, error) {
	if len(c.redo) == 0 {
		return nil, nil
	}
	r := c.redo[len(c.redo)-1]
	c.redo = c.redo[:len(c.redo)-1]
	inv, err := Invert(r, c.Text)
	if err != nil {
		return nil, err
	}
	out, err := c.local(r, false)
	if err != nil {
		return nil, err
	}
	c.undo = append(c.undo, inv)
	return out, nil
}

// Operational transformation (OT) for plain text, the model behind the
// Jupiter system and, in spirit, behind Google Wave and live editors like
// Google Docs.
//
// An operation walks over the whole document once, left to right, as a list
// of components: retain n code points, insert a string, or delete n code
// points. "abc" -> "aXbc" is [1 "X" 2]. Because every operation covers the
// whole document, two operations made on the same version can be compared
// component by component, which is what Transform does.
//
// The three functions that matter:
//
//   - Apply(doc, op) runs an operation on a text.
//   - Transform(a, b) takes two concurrent operations made on the same text
//     and returns (a', b') such that apply(apply(S, a), b') ==
//     apply(apply(S, b), a'). That equation is the TP1 property; a central
//     server that orders all operations only needs TP1 (peer-to-peer OT also
//     needs TP2, which is much harder to get right).
//   - Compose(a, b) merges two consecutive operations into one, so a client
//     that is waiting for an acknowledgement can keep typing into a single
//     buffered operation.
//
// Lengths count Unicode code points (runes), never bytes, so a client in a
// browser (UTF-16) and this server must agree on that conversion at the edge.
//
// Author: Animesh Kumar Dubey
package collab

import (
	"encoding/json"
	"errors"
	"fmt"
	"strconv"
	"strings"
	"unicode/utf8"
)

// Component is one step of an operation. Exactly one field is set.
type Component struct {
	Retain int    // > 0: keep the next Retain code points
	Insert string // != "": insert this text
	Delete int    // > 0: remove the next Delete code points
}

func (c Component) isRetain() bool { return c.Retain > 0 }
func (c Component) isInsert() bool { return c.Insert != "" }
func (c Component) isDelete() bool { return c.Delete > 0 }
func (c Component) insLen() int    { return utf8.RuneCountInString(c.Insert) }

// Op is an operation: components that together cover the whole document.
// The zero value is the no-op on the empty document. Build one with Retain,
// Insert and Delete, which keep it in a canonical form (adjacent components
// of the same kind merged, an insert always before an adjacent delete), so
// two equal edits always have equal Ops.
type Op []Component

// ErrBadOp is returned when an operation does not fit the text or the other
// operation it is combined with.
var ErrBadOp = errors.New("operation does not fit")

// Retain appends "keep n code points".
func (o *Op) Retain(n int) *Op {
	if n <= 0 {
		return o
	}
	if k := len(*o); k > 0 && (*o)[k-1].isRetain() {
		(*o)[k-1].Retain += n
		return o
	}
	*o = append(*o, Component{Retain: n})
	return o
}

// Insert appends "insert s". An insert right after a delete is moved before
// it (deleting then inserting at one point equals inserting then deleting).
func (o *Op) Insert(s string) *Op {
	if s == "" {
		return o
	}
	k := len(*o)
	switch {
	case k > 0 && (*o)[k-1].isInsert():
		(*o)[k-1].Insert += s
	case k > 0 && (*o)[k-1].isDelete():
		if k > 1 && (*o)[k-2].isInsert() {
			(*o)[k-2].Insert += s
		} else {
			del := (*o)[k-1]
			(*o)[k-1] = Component{Insert: s}
			*o = append(*o, del)
		}
	default:
		*o = append(*o, Component{Insert: s})
	}
	return o
}

// Delete appends "delete n code points".
func (o *Op) Delete(n int) *Op {
	if n <= 0 {
		return o
	}
	if k := len(*o); k > 0 && (*o)[k-1].isDelete() {
		(*o)[k-1].Delete += n
		return o
	}
	*o = append(*o, Component{Delete: n})
	return o
}

// BaseLen is the length of the text the operation applies to.
func (o Op) BaseLen() int {
	n := 0
	for _, c := range o {
		n += c.Retain + c.Delete
	}
	return n
}

// TargetLen is the length of the text after the operation.
func (o Op) TargetLen() int {
	n := 0
	for _, c := range o {
		n += c.Retain + c.insLen()
	}
	return n
}

// IsNoop reports whether the operation changes nothing.
func (o Op) IsNoop() bool {
	for _, c := range o {
		if !c.isRetain() {
			return false
		}
	}
	return true
}

// Inserted and Deleted count the code points the operation adds and removes.
func (o Op) Inserted() int {
	n := 0
	for _, c := range o {
		n += c.insLen()
	}
	return n
}

// Deleted counts removed code points.
func (o Op) Deleted() int {
	n := 0
	for _, c := range o {
		n += c.Delete
	}
	return n
}

// String prints the operation the way its JSON looks: [1 "X" -2].
func (o Op) String() string {
	parts := make([]string, len(o))
	for i, c := range o {
		switch {
		case c.isRetain():
			parts[i] = strconv.Itoa(c.Retain)
		case c.isInsert():
			parts[i] = strconv.Quote(c.Insert)
		default:
			parts[i] = strconv.Itoa(-c.Delete)
		}
	}
	return "[" + strings.Join(parts, " ") + "]"
}

// MarshalJSON writes the compact wire form used by ot.js and ShareDB's
// text type: a positive number retains, a string inserts, a negative number
// deletes. [1,"X",-2].
func (o Op) MarshalJSON() ([]byte, error) {
	parts := make([]any, len(o))
	for i, c := range o {
		switch {
		case c.isRetain():
			parts[i] = c.Retain
		case c.isInsert():
			parts[i] = c.Insert
		default:
			parts[i] = -c.Delete
		}
	}
	return json.Marshal(parts)
}

// UnmarshalJSON reads the wire form and normalises it.
func (o *Op) UnmarshalJSON(data []byte) error {
	var raw []json.RawMessage
	if err := json.Unmarshal(data, &raw); err != nil {
		return err
	}
	var out Op
	for _, r := range raw {
		var s string
		if err := json.Unmarshal(r, &s); err == nil {
			if s == "" {
				return fmt.Errorf("%w: empty insert", ErrBadOp)
			}
			out.Insert(s)
			continue
		}
		var n int
		if err := json.Unmarshal(r, &n); err != nil || n == 0 {
			return fmt.Errorf("%w: component %s is not a non-zero integer or a string", ErrBadOp, r)
		}
		if n > 0 {
			out.Retain(n)
		} else {
			out.Delete(-n)
		}
	}
	*o = out
	return nil
}

// Apply runs the operation on a text.
func Apply(doc string, op Op) (string, error) {
	out, err := ApplyRunes([]rune(doc), op)
	return string(out), err
}

// ApplyRunes runs the operation on a text held as code points and returns a
// new slice (the input is not changed).
func ApplyRunes(doc []rune, op Op) ([]rune, error) {
	if op.BaseLen() != len(doc) {
		return nil, fmt.Errorf("%w: base length %d, document length %d", ErrBadOp, op.BaseLen(), len(doc))
	}
	out := make([]rune, 0, op.TargetLen())
	i := 0
	for _, c := range op {
		switch {
		case c.isRetain():
			out = append(out, doc[i:i+c.Retain]...)
			i += c.Retain
		case c.isInsert():
			out = append(out, []rune(c.Insert)...)
		default:
			i += c.Delete
		}
	}
	return out, nil
}

// cursor walks the components of an operation and lets the caller consume
// part of the current one.
type cursor struct {
	op  Op
	i   int
	cur Component
	ok  bool
}

func newCursor(op Op) *cursor {
	c := &cursor{op: op}
	c.next()
	return c
}

func (c *cursor) next() {
	if c.i < len(c.op) {
		c.cur, c.ok = c.op[c.i], true
		c.i++
		return
	}
	c.cur, c.ok = Component{}, false
}

// Compose returns one operation with the effect of a followed by b.
func Compose(a, b Op) (Op, error) {
	if a.TargetLen() != b.BaseLen() {
		return nil, fmt.Errorf("%w: compose needs a's target length (%d) to equal b's base length (%d)", ErrBadOp, a.TargetLen(), b.BaseLen())
	}
	var out Op
	x, y := newCursor(a), newCursor(b)
	for x.ok || y.ok {
		if x.ok && x.cur.isDelete() {
			out.Delete(x.cur.Delete)
			x.next()
			continue
		}
		if y.ok && y.cur.isInsert() {
			out.Insert(y.cur.Insert)
			y.next()
			continue
		}
		if !x.ok || !y.ok {
			return nil, fmt.Errorf("%w: compose ran off one operation", ErrBadOp)
		}
		switch {
		case x.cur.isRetain() && y.cur.isRetain():
			n := min(x.cur.Retain, y.cur.Retain)
			out.Retain(n)
			x.cur.Retain -= n
			y.cur.Retain -= n
		case x.cur.isInsert() && y.cur.isDelete():
			r := []rune(x.cur.Insert)
			n := min(len(r), y.cur.Delete)
			x.cur.Insert = string(r[n:])
			y.cur.Delete -= n
		case x.cur.isInsert() && y.cur.isRetain():
			r := []rune(x.cur.Insert)
			n := min(len(r), y.cur.Retain)
			out.Insert(string(r[:n]))
			x.cur.Insert = string(r[n:])
			y.cur.Retain -= n
		case x.cur.isRetain() && y.cur.isDelete():
			n := min(x.cur.Retain, y.cur.Delete)
			out.Delete(n)
			x.cur.Retain -= n
			y.cur.Delete -= n
		}
		if x.cur == (Component{}) {
			x.next()
		}
		if y.cur == (Component{}) {
			y.next()
		}
	}
	return out, nil
}

// Transform takes two operations a and b made concurrently on the same text
// and returns a' (a rebased onto b) and b' (b rebased onto a). When both
// insert at the same point, a's text goes first in both results: the tie is
// broken the same way on every site, which is what makes TP1 hold.
func Transform(a, b Op) (Op, Op, error) { return transform(a, b, false) }

// TransformBroken is the classic divergence bug, kept for the lesson and its
// regression test: on an insert/insert tie each side puts the OTHER side's
// text first. Each result looks reasonable on its own, but the two sites end
// with "XY" and "YX". Never use it.
func TransformBroken(a, b Op) (Op, Op, error) { return transform(a, b, true) }

func transform(a, b Op, broken bool) (Op, Op, error) {
	if a.BaseLen() != b.BaseLen() {
		return nil, nil, fmt.Errorf("%w: concurrent operations need the same base length (%d, %d)", ErrBadOp, a.BaseLen(), b.BaseLen())
	}
	var ap, bp Op
	x, y := newCursor(a), newCursor(b)
	for x.ok || y.ok {
		if broken && x.ok && y.ok && x.cur.isInsert() && y.cur.isInsert() {
			// The bug: both sides defer to the other side's insert.
			ap.Retain(y.cur.insLen()).Insert(x.cur.Insert)
			bp.Retain(x.cur.insLen()).Insert(y.cur.Insert)
			x.next()
			y.next()
			continue
		}
		if x.ok && x.cur.isInsert() {
			ap.Insert(x.cur.Insert)
			bp.Retain(x.cur.insLen())
			x.next()
			continue
		}
		if y.ok && y.cur.isInsert() {
			ap.Retain(y.cur.insLen())
			bp.Insert(y.cur.Insert)
			y.next()
			continue
		}
		if !x.ok || !y.ok {
			return nil, nil, fmt.Errorf("%w: transform ran off one operation", ErrBadOp)
		}
		switch {
		case x.cur.isRetain() && y.cur.isRetain():
			n := min(x.cur.Retain, y.cur.Retain)
			ap.Retain(n)
			bp.Retain(n)
			x.cur.Retain -= n
			y.cur.Retain -= n
		case x.cur.isDelete() && y.cur.isDelete():
			// Both deleted the same text: neither result deletes it again.
			n := min(x.cur.Delete, y.cur.Delete)
			x.cur.Delete -= n
			y.cur.Delete -= n
		case x.cur.isDelete() && y.cur.isRetain():
			n := min(x.cur.Delete, y.cur.Retain)
			ap.Delete(n)
			x.cur.Delete -= n
			y.cur.Retain -= n
		case x.cur.isRetain() && y.cur.isDelete():
			n := min(x.cur.Retain, y.cur.Delete)
			bp.Delete(n)
			x.cur.Retain -= n
			y.cur.Delete -= n
		}
		if x.cur == (Component{}) {
			x.next()
		}
		if y.cur == (Component{}) {
			y.next()
		}
	}
	return ap, bp, nil
}

// Invert returns the operation that undoes op, given the text op was
// applied to (a delete can only be undone if we know what was deleted).
func Invert(op Op, before []rune) (Op, error) {
	if op.BaseLen() != len(before) {
		return nil, fmt.Errorf("%w: invert needs the text the operation was applied to", ErrBadOp)
	}
	var inv Op
	i := 0
	for _, c := range op {
		switch {
		case c.isRetain():
			inv.Retain(c.Retain)
			i += c.Retain
		case c.isInsert():
			inv.Delete(c.insLen())
		default:
			inv.Insert(string(before[i : i+c.Delete]))
			i += c.Delete
		}
	}
	return inv, nil
}

// TransformIndex moves a cursor position (or a comment anchor) through an
// operation. Text inserted exactly at the cursor goes before it when
// insertBefore is true (another user typing at my caret pushes my caret
// right), after it otherwise.
func TransformIndex(op Op, pos int, insertBefore bool) int {
	newPos, i := pos, 0
	for _, c := range op {
		if i > pos || (i == pos && !c.isInsert()) {
			break
		}
		switch {
		case c.isRetain():
			i += c.Retain
		case c.isInsert():
			if i < pos || insertBefore {
				newPos += c.insLen()
			}
		default:
			newPos -= min(c.Delete, pos-i)
			i += c.Delete
		}
	}
	return newPos
}

// InsertAt builds "insert s at pos" for a document of docLen code points.
func InsertAt(docLen, pos int, s string) Op {
	var op Op
	op.Retain(pos).Insert(s).Retain(docLen - pos)
	return op
}

// DeleteAt builds "delete n code points at pos".
func DeleteAt(docLen, pos, n int) Op {
	var op Op
	op.Retain(pos).Delete(n).Retain(docLen - pos - n)
	return op
}

// Diff builds an operation that turns old into new by keeping the common
// prefix and suffix and replacing the middle. Restoring an old version uses
// it: the restore is a normal forward edit, so it transforms against
// concurrent edits like any other and history is never rewritten.
func Diff(old, new []rune) Op {
	p := 0
	for p < len(old) && p < len(new) && old[p] == new[p] {
		p++
	}
	s := 0
	for s < len(old)-p && s < len(new)-p && old[len(old)-1-s] == new[len(new)-1-s] {
		s++
	}
	var op Op
	op.Retain(p).Delete(len(old) - p - s).Insert(string(new[p : len(new)-s])).Retain(s)
	return op
}

// The data model: objects, usersets and relation tuples.
//
//	doc:readme#viewer@user:ann            ann may view the document
//	doc:readme#viewer@group:eng#member    so may every member of the group
//	doc:readme#parent@folder:plans        the document lies in a folder
//
// Author: Animesh Kumar Dubey

package permission

import (
	"fmt"
	"sort"
	"strings"
	"time"
)

// Version is a position in the main region's commit log. Every write that
// changes something gets the next one, and the state of all permissions "at
// version v" is what the first v commits left behind.
type Version int64

// Snapshot is a version together with a moment at which it was the newest
// one. The version says what a check sees; the moment says how old that is.
type Snapshot struct {
	Version Version
	AsOf    time.Time
}

// Object is one thing: a user, a group, a folder, a document.
type Object struct{ Type, ID string }

// String returns "type:id".
func (o Object) String() string { return o.Type + ":" + o.ID }

// Subject is what a tuple points at. Without a relation it is one object (a
// user, or the parent folder); with one it is a userset: everybody who has
// the relation to the object. The same pair also names the left side of a
// tuple, "the viewers of doc:readme".
type Subject struct {
	Object
	Relation string
}

// String returns "type:id" or "type:id#relation".
func (s Subject) String() string {
	if s.Relation == "" {
		return s.Object.String()
	}
	return s.Object.String() + "#" + s.Relation
}

// Tuple is one stored fact: Subject has the relation to the object.
type Tuple struct {
	Object   Object
	Relation string
	Subject  Subject
}

// Set returns the left side of the tuple as a userset.
func (t Tuple) Set() Subject { return Subject{t.Object, t.Relation} }

// String returns "object#relation@subject".
func (t Tuple) String() string { return t.Set().String() + "@" + t.Subject.String() }

const maxName = 128

// validName accepts letters, digits and _ - . / only. The separators of the
// text form (: # @) can never be part of a name, so two different tuples
// never have the same text.
func validName(s string) bool {
	if s == "" || len(s) > maxName {
		return false
	}
	for _, c := range []byte(s) {
		switch {
		case c >= 'a' && c <= 'z', c >= 'A' && c <= 'Z', c >= '0' && c <= '9':
		case c == '_', c == '-', c == '.', c == '/':
		default:
			return false
		}
	}
	return true
}

// ParseObject reads "type:id".
func ParseObject(s string) (Object, error) {
	typ, id, _ := strings.Cut(s, ":")
	if !validName(typ) || !validName(id) {
		return Object{}, fmt.Errorf("%w: %q is not type:id", ErrBadRequest, s)
	}
	return Object{typ, id}, nil
}

// ParseSubject reads "type:id" or "type:id#relation".
func ParseSubject(s string) (Subject, error) {
	left, relation, has := strings.Cut(s, "#")
	o, err := ParseObject(left)
	if err != nil {
		return Subject{}, err
	}
	if has && !validName(relation) {
		return Subject{}, fmt.Errorf("%w: %q has no valid relation after #", ErrBadRequest, s)
	}
	return Subject{o, relation}, nil
}

// ParseTuple reads "object#relation@subject".
func ParseTuple(s string) (Tuple, error) {
	left, right, _ := strings.Cut(s, "@")
	set, err := ParseSubject(left)
	if err != nil {
		return Tuple{}, err
	}
	if set.Relation == "" {
		return Tuple{}, fmt.Errorf("%w: %q has no relation", ErrBadRequest, s)
	}
	subject, err := ParseSubject(right)
	if err != nil {
		return Tuple{}, err
	}
	return Tuple{set.Object, set.Relation, subject}, nil
}

// MustTuple is ParseTuple for literals in tests and examples; it panics on
// bad input.
func MustTuple(s string) Tuple {
	t, err := ParseTuple(s)
	if err != nil {
		panic(err)
	}
	return t
}

// MarshalText makes objects JSON strings.
func (o Object) MarshalText() ([]byte, error) { return []byte(o.String()), nil }

// UnmarshalText reads the text form of an object.
func (o *Object) UnmarshalText(b []byte) (err error) {
	*o, err = ParseObject(string(b))
	return err
}

// MarshalText makes subjects JSON strings.
func (s Subject) MarshalText() ([]byte, error) { return []byte(s.String()), nil }

// UnmarshalText reads the text form of a subject.
func (s *Subject) UnmarshalText(b []byte) (err error) {
	*s, err = ParseSubject(string(b))
	return err
}

// MarshalText makes tuples JSON strings.
func (t Tuple) MarshalText() ([]byte, error) { return []byte(t.String()), nil }

// UnmarshalText reads the text form of a tuple.
func (t *Tuple) UnmarshalText(b []byte) (err error) {
	*t, err = ParseTuple(string(b))
	return err
}

func (s Subject) less(o Subject) bool {
	if s.Type != o.Type {
		return s.Type < o.Type
	}
	if s.ID != o.ID {
		return s.ID < o.ID
	}
	return s.Relation < o.Relation
}

func sortSubjects(s []Subject) { sort.Slice(s, func(i, j int) bool { return s[i].less(s[j]) }) }

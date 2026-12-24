// Tests for the schema language and everything it refuses.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"strings"
	"testing"
)

func TestDefaultSchema(t *testing.T) {
	s := MustSchema(DefaultSchema)
	if got := strings.Join(s.Types(), " "); got != "doc folder group user" {
		t.Error(got)
	}
	d, err := s.Relation("doc", "viewer")
	if err != nil || d.Rule.String() != "(this | parent->viewer | editor) - banned" {
		t.Errorf("%v %v", d.Rule, err)
	}
	if !s.Nestable("group", "member") || s.Nestable("doc", "viewer") || s.Nestable("doc", "owner") {
		t.Error("only group#member is pure nested membership")
	}
}

func TestNestableNeedsMembershipAllTheWayDown(t *testing.T) {
	s := MustSchema(`type user
type team { lead: user
  member: user | team#member | squad#all }
type squad { member: user
  all: user | squad#all = this | member }`)
	if s.Nestable("squad", "all") || s.Nestable("team", "member") {
		t.Error("team#member can lead to squad#all, which has a rule of its own")
	}
}

func TestSchemaErrors(t *testing.T) {
	doc := func(body string) string {
		return "type user\ntype folder { viewer: user }\ntype doc {\n" + body + "\n}"
	}
	for _, c := range []struct{ name, text, want string }{
		{"no type", "user", `expected "type"`},
		{"empty name", "type", `expected a type name`},
		{"bad character", "type user $", `expected "type", found "$"`},
		{"type twice", "type user type user", "type user is defined twice"},
		{"relation twice", doc("a: user\na: user"), "relation doc#a is defined twice"},
		{"reserved word", doc("this: user"), "this is a reserved word"},
		{"nothing said", doc("a"), "needs subject types"},
		{"no close", "type user type doc { a: user", `expected a relation name, found ""`},
		{"unknown subject type", doc("a: robot"), "accepts unknown type robot"},
		{"unknown subject relation", doc("a: folder#owner"), "accepts unknown relation folder#owner"},
		{"unknown relation", doc("a = b"), "uses unknown relation b"},
		{"computed cycle", doc("a = b\nb = c | a\nc: user"), "is computed from itself"},
		{"arrow over nothing", doc("a = up->viewer"), "follows unknown relation up"},
		{"arrow over usersets", doc("up: folder#viewer\na = up->viewer"), "must hold plain objects only"},
		{"arrow over a rule", doc("u: folder\nup = u\na = up->viewer"), "must hold plain objects only"},
		{"arrow to nothing", doc("up: folder\na = up->editor"), "asks for folder#editor, which does not exist"},
		{"two errors", doc("a = b | up->viewer"), "uses unknown relation b"},
		{"this without subjects", doc("b: user\na = this | b"), "uses this but accepts no subjects"},
		{"subjects without this", doc("b: user\na: user = b"), "its rule never uses this"},
		{"exclusion without a base", doc("b: user\na = - b"), "an exclusion needs a base"},
		{"two exclusions", doc("b: user\na = b - b - b"), "one base and one removed part"},
		{"mixed operators", doc("b: user\nc: user\na = b | c - b"), "put parentheses around"},
		{"open parenthesis", doc("b: user\na = (b | b"), `expected ")"`},
		{"excludes itself", doc("a: user | doc#a = this - a"), "computed from itself"},
		{"excludes itself through a userset", doc("a: user = this - b\nb: user | doc#a"), "doc#a excludes doc#b, which depends on doc#a again"},
		{"excludes itself directly", doc("up: doc\na: user = this - up->a"), "doc#a excludes doc#a"},
	} {
		if _, err := ParseSchema(c.text); err == nil || !strings.Contains(err.Error(), c.want) {
			t.Errorf("%s: got %v, want %q", c.name, err, c.want)
		}
	}
	defer func() {
		if recover() == nil {
			t.Error("MustSchema accepted nonsense")
		}
	}()
	MustSchema("nonsense")
}

func TestRuleTextCanBeReadAgain(t *testing.T) {
	s := MustSchema(`type user
type doc { // a comment
  b: user
  c: user
  a: user = ((this & b) | (b - c)) & c
}`)
	d, _ := s.Relation("doc", "a")
	if d.Rule.String() != "((this & b) | (b - c)) & c" {
		t.Error(d.Rule.String())
	}
}

func TestCheckTuple(t *testing.T) {
	s := MustSchema(DefaultSchema)
	if err := s.CheckTuple(MustTuple("doc:x#viewer@group:g#member")); err != nil {
		t.Error(err)
	}
	for _, bad := range []string{"robot:x#viewer@user:y", "doc:x#reader@user:y", "doc:x#owner@group:g#member", "doc:x#parent@user:y"} {
		wantErr(t, s.CheckTuple(MustTuple(bad)), ErrBadRequest)
	}
}

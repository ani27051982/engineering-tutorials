// Unit tests for interpreter.go in the interpreter package.
//
// Author: Animesh Kumar Dubey

package interpreter_test

import (
	"errors"
	"reflect"
	"testing"

	in "tutorials/designpatterns/behavioral/interpreter"
)

func TestTokenizeKindsAndWhitespace(t *testing.T) {
	got, err := in.Tokenize(" 12+x_1\t*(\n_y)")
	if err != nil {
		t.Fatal(err)
	}
	want := []in.Token{{Kind: in.TokenNumber, Text: "12"}, {Kind: in.TokenOperator, Text: "+"},
		{Kind: in.TokenIdentifier, Text: "x_1"}, {Kind: in.TokenOperator, Text: "*"},
		{Kind: in.TokenOperator, Text: "("}, {Kind: in.TokenIdentifier, Text: "_y"}, {Kind: in.TokenOperator, Text: ")"}}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("got %v", got)
	}
}

func TestTokenizeRejectsBadCharactersAndHugeLiterals(t *testing.T) {
	for _, s := range []string{"2 $ 3", "1.5", "é", "\u212a", "9007199254740992", "99999999999999999999"} {
		if _, err := in.Tokenize(s); !errors.Is(err, in.ErrSyntax) {
			t.Errorf("%q: err = %v", s, err)
		}
	}
}

func TestParseBuildsTheExpectedTree(t *testing.T) {
	got, _ := in.Parse("1 + 2 * x")
	want := in.Add{Left: in.Number{Value: 1}, Right: in.Multiply{Left: in.Number{Value: 2}, Right: in.Variable{Name: "x"}}}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("got %#v", got)
	}
	got, _ = in.Parse("-(a - 1)")
	if !reflect.DeepEqual(got, in.Negate{Operand: in.Subtract{Left: in.Variable{Name: "a"}, Right: in.Number{Value: 1}}}) {
		t.Fatalf("got %#v", got)
	}
}

func TestPrecedenceAssociativityAndCanonicalForm(t *testing.T) {
	cases := []struct {
		src, canonical string
		value          int64
	}{
		{"1 + 2 * 3", "(1 + (2 * 3))", 7},
		{"(1 + 2) * 3", "((1 + 2) * 3)", 9},
		{"10 - 3 - 2", "((10 - 3) - 2)", 5},
		{"100 / 10 / 5", "((100 / 10) / 5)", 2},
		{"-7 / 2", "((-7) / 2)", -3},
		{"7 / -2", "(7 / (-2))", -3},
		{"--4", "(-(-4))", 4},
		{"((7))", "7", 7},
	}
	for _, c := range cases {
		tree, err := in.Parse(c.src)
		if err != nil {
			t.Fatalf("%q: %v", c.src, err)
		}
		v, err := tree.Eval(nil)
		if tree.String() != c.canonical || err != nil || v != c.value {
			t.Errorf("%q: %s = %d (%v), want %s = %d", c.src, tree, v, err, c.canonical, c.value)
		}
	}
}

func TestCanonicalStringParsesBackToTheSameTree(t *testing.T) {
	tree, _ := in.Parse("a * -b + c / (d - 1)")
	again, err := in.Parse(tree.String())
	if err != nil || !reflect.DeepEqual(tree, again) {
		t.Fatalf("%v / %v", again, err)
	}
}

func TestOneTreeServesManyContexts(t *testing.T) {
	tree, _ := in.Parse("price * qty")
	if v, _ := tree.Eval(map[string]int64{"price": 1999, "qty": 3}); v != 5997 {
		t.Fatalf("got %d", v)
	}
	if v, _ := tree.Eval(map[string]int64{"price": 5, "qty": 0}); v != 0 {
		t.Fatalf("got %d", v)
	}
}

func TestEvaluationErrors(t *testing.T) {
	if _, err := in.Evaluate("Price", map[string]int64{"price": 1}); !errors.Is(err, in.ErrUnknownVariable) {
		t.Errorf("case sensitive: err = %v", err)
	}
	for _, s := range []string{"1 / 0", "1 / (2 - 2)", "0 * (1 / 0)"} {
		if _, err := in.Evaluate(s, nil); !errors.Is(err, in.ErrDivisionByZero) {
			t.Errorf("%q: err = %v", s, err)
		}
	}
}

func TestSyntaxErrors(t *testing.T) {
	for _, s := range []string{"", "  ", "1 +", "(1 + 2", "1 + 2)", "1 2", "* 3", "()", "3 (4)", "-"} {
		if tree, err := in.Parse(s); !errors.Is(err, in.ErrSyntax) || tree != nil {
			t.Errorf("%q: tree %v, err %v", s, tree, err)
		}
	}
}

func TestNodesCanBeBuiltByHand(t *testing.T) {
	tree := in.Divide{Left: in.Number{Value: -9}, Right: in.Number{Value: 4}}
	v, err := tree.Eval(nil)
	if tree.String() != "(-9 / 4)" || v != -2 || err != nil {
		t.Fatalf("%s = %d (%v)", tree, v, err)
	}
}

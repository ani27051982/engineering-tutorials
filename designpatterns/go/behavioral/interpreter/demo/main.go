// Command demo runs the Interpreter lesson and prints each step.
//
// A tiny arithmetic language: Tokenize splits a rule into tokens, Parse
// builds an expression tree (one Go type per grammar rule), and Eval walks
// the tree with variables from a context map. The demo shows precedence and
// parentheses in the printed tree, unary minus, integer division, reusing
// one parsed tree with different contexts, and the syntax, unknown-variable
// and division-by-zero errors.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./behavioral/interpreter/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/designpatterns/behavioral/interpreter"
)

func main() {
	fmt.Println("== Interpreter ==")
	toks, _ := interpreter.Tokenize("price * qty - 5")
	texts := make([]string, len(toks))
	for i, t := range toks {
		texts[i] = t.Text
	}
	fmt.Printf("Tokenize(price * qty - 5) -> %q\n", texts)

	// String() prints the tree fully parenthesised, which makes precedence visible.
	for _, src := range []string{"2 + 3 * 4", "(2 + 3) * 4", "-x + 10", "7 / 2", "-7 / 2"} {
		tree, _ := interpreter.Parse(src)
		v, _ := tree.Eval(map[string]int64{"x": 4})
		fmt.Printf("%-12s -> tree %s = %d\n", src, tree, v)
	}

	// Parse once, evaluate many times with different variables.
	rule, _ := interpreter.Parse("price * qty - discount")
	for _, ctx := range []map[string]int64{
		{"price": 250, "qty": 4, "discount": 100},
		{"price": 250, "qty": 10, "discount": 500},
	} {
		v, _ := rule.Eval(ctx)
		fmt.Printf("%s with %v -> %d\n", rule, ctx, v)
	}

	// Error paths: each is a sentinel error, wrapped with the details.
	for _, src := range []string{"2 +", "(1 + 2", "3 $ 4", "a * 2", "10 / (5 - 5)"} {
		if _, err := interpreter.Evaluate(src, map[string]int64{}); err != nil {
			fmt.Printf("Evaluate(%q) -> error: %v\n", src, err)
		}
	}
}

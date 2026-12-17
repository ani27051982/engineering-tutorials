// Command demo runs the Feature Flags lesson and prints each step.
//
// A flag is evaluated in a fixed order: kill switch, allowlist, denylist,
// attribute rules, percentage rollout, default. Every answer comes with the
// reason, which is what you log when a user asks "why do I see this?". The
// rollout uses a stable hash of flag name + user id, so a user's answer does
// not flicker between requests. The demo also shows the zero-value trap and
// the duplicate, bad-percent and unknown-flag errors.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/featureflags/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	ff "tutorials/designpatterns/microservices/featureflags"
)

func main() {
	fmt.Println("== Feature flags ==")
	flags := ff.New()
	def := ff.NewFlagDefinition("new-checkout") // Enabled: true, unlike the zero value
	def.Allowlist = []string{"qa-1"}
	def.Denylist = []string{"vip-9"}
	def.Rules = []ff.AttributeRule{{Attribute: "country", Equals: "DE", Value: true}}
	def.RolloutPercent = 0
	_ = flags.Define(def)

	eval := func(label string, ctx ff.EvaluationContext) {
		e := flags.Evaluate("new-checkout", ctx, false)
		fmt.Printf("%-28s -> %-5v (%s)\n", label, e.Value, e.Reason)
	}
	eval("qa-1", ff.EvaluationContext{UserID: "qa-1"})
	eval("vip-9 in DE", ff.EvaluationContext{UserID: "vip-9", Attributes: map[string]string{"country": "DE"}})
	eval("u-1 in DE", ff.EvaluationContext{UserID: "u-1", Attributes: map[string]string{"country": "DE"}})
	eval("u-1 in FR", ff.EvaluationContext{UserID: "u-1", Attributes: map[string]string{"country": "FR"}})

	// Percentage rollout: count how many of 100 users get the feature.
	for _, pct := range []int{10, 50} {
		_ = flags.SetRollout("new-checkout", pct)
		on := 0
		for i := 0; i < 100; i++ {
			if flags.IsEnabled("new-checkout", ff.EvaluationContext{UserID: fmt.Sprintf("user-%d", i)}, false) {
				on++
			}
		}
		fmt.Printf("SetRollout(%d) -> %d of 100 users enabled\n", pct, on)
	}

	// The kill switch beats everything, even the allowlist.
	_ = flags.Kill("new-checkout")
	eval("Kill(); qa-1", ff.EvaluationContext{UserID: "qa-1"})
	_ = flags.Enable("new-checkout")
	eval("Enable(); qa-1", ff.EvaluationContext{UserID: "qa-1"})

	// Edge case: a flag built from the zero value has Enabled == false, i.e. killed.
	_ = flags.Define(ff.FlagDefinition{Name: "zero-value", DefaultValue: true})
	e := flags.Evaluate("zero-value", ff.EvaluationContext{UserID: "u-1"}, true)
	fmt.Printf("zero-value FlagDefinition    -> %-5v (%s)\n", e.Value, e.Reason)

	e = flags.Evaluate("missing", ff.EvaluationContext{UserID: "u-1"}, true)
	fmt.Printf("Evaluate(missing, default true) -> %v (%s)\n", e.Value, e.Reason)
	if err := flags.Define(ff.NewFlagDefinition("new-checkout")); err != nil {
		fmt.Printf("Define(new-checkout again) -> error: %v\n", err)
	}
	if err := flags.SetRollout("new-checkout", 150); err != nil {
		fmt.Printf("SetRollout(150) -> error: %v\n", err)
	}
	if err := flags.Kill("missing"); err != nil {
		fmt.Printf("Kill(missing) -> error: %v\n", err)
	}
}

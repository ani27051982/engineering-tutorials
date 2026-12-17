// Unit tests for featureflags.go in the featureflags package.
//
// Author: Animesh Kumar Dubey

package featureflags_test

import (
	"errors"
	"fmt"
	"testing"

	"tutorials/designpatterns/microservices/canary"
	ff "tutorials/designpatterns/microservices/featureflags"
)

func store(t *testing.T) *ff.FeatureFlags {
	t.Helper()
	flags := ff.New()
	def := ff.NewFlagDefinition("new-checkout")
	def.Allowlist = []string{"qa-1"}
	def.Denylist = []string{"vip-7"}
	def.Rules = []ff.AttributeRule{{"country", "DE", true}, {"plan", "free", false}}
	if err := flags.Define(def); err != nil {
		t.Fatal(err)
	}
	return flags
}

func ctx(user string, attrs ...string) ff.EvaluationContext {
	m := map[string]string{}
	for i := 0; i+1 < len(attrs); i += 2 {
		m[attrs[i]] = attrs[i+1]
	}
	return ff.EvaluationContext{UserID: user, Attributes: m}
}

func expect(t *testing.T, got, want ff.Evaluation) {
	t.Helper()
	if got != want {
		t.Fatalf("got %+v, want %+v", got, want)
	}
}

func TestAllowlistAndDenylist(t *testing.T) {
	flags := store(t)
	expect(t, flags.Evaluate("new-checkout", ctx("qa-1"), false), ff.Evaluation{true, ff.ReasonAllowlist})
	expect(t, flags.Evaluate("new-checkout", ctx("vip-7", "country", "DE"), true), ff.Evaluation{false, ff.ReasonDenylist})
}

func TestFirstMatchingRuleWinsAndMatchingIsExact(t *testing.T) {
	flags := store(t)
	expect(t, flags.Evaluate("new-checkout", ctx("u", "plan", "free", "country", "DE"), false), ff.Evaluation{true, ff.ReasonRule})
	expect(t, flags.Evaluate("new-checkout", ctx("u", "plan", "free"), true), ff.Evaluation{false, ff.ReasonRule})
	expect(t, flags.Evaluate("new-checkout", ctx("u", "country", "de"), false), ff.Evaluation{false, ff.ReasonDefault})
}

func TestKillSwitchOverridesEverything(t *testing.T) {
	flags := store(t)
	flags.Kill("new-checkout")
	expect(t, flags.Evaluate("new-checkout", ctx("qa-1"), true), ff.Evaluation{false, ff.ReasonKillSwitch})
	flags.Enable("new-checkout")
	if !flags.IsEnabled("new-checkout", ctx("qa-1"), false) {
		t.Fatal("enable did not undo kill")
	}
}

func TestRolloutOf100And0(t *testing.T) {
	flags := store(t)
	flags.SetRollout("new-checkout", 100)
	expect(t, flags.Evaluate("new-checkout", ctx("user-3"), false), ff.Evaluation{true, ff.ReasonRollout})
	expect(t, flags.Evaluate("new-checkout", ctx(""), false), ff.Evaluation{false, ff.ReasonDefault})
	flags.SetRollout("new-checkout", 0)
	expect(t, flags.Evaluate("new-checkout", ctx("user-3"), false), ff.Evaluation{false, ff.ReasonDefault})
}

func TestRolloutFollowsTheFlagUserBucket(t *testing.T) {
	flags := ff.New()
	def := ff.NewFlagDefinition("f")
	def.RolloutPercent = 40
	flags.Define(def)
	for i := range 50 {
		user := fmt.Sprintf("user-%d", i)
		if got, want := flags.IsEnabled("f", ctx(user), false), canary.StableBucket("f:"+user) < 40; got != want {
			t.Fatalf("%s: %v, want %v", user, got, want)
		}
	}
}

func TestFlagDefaultAndCallerDefault(t *testing.T) {
	flags := ff.New()
	def := ff.NewFlagDefinition("beta")
	def.DefaultValue = true
	flags.Define(def)
	expect(t, flags.Evaluate("beta", ctx("u"), false), ff.Evaluation{true, ff.ReasonDefault})
	expect(t, flags.Evaluate("ghost", ctx("u"), true), ff.Evaluation{true, ff.ReasonUnknownFlag})
}

func TestInvalidDefinitions(t *testing.T) {
	flags := store(t)
	cases := []struct {
		def  ff.FlagDefinition
		want error
	}{
		{ff.NewFlagDefinition(""), ff.ErrEmptyName},
		{ff.FlagDefinition{Name: "x", Enabled: true, RolloutPercent: 101}, ff.ErrBadPercent},
		{ff.FlagDefinition{Name: "x", Enabled: true, RolloutPercent: -1}, ff.ErrBadPercent},
		{ff.NewFlagDefinition("new-checkout"), ff.ErrDuplicate},
	}
	for _, c := range cases {
		if err := flags.Define(c.def); !errors.Is(err, c.want) {
			t.Errorf("Define(%+v) = %v, want %v", c.def, err, c.want)
		}
	}
}

func TestOperationsOnUnknownFlags(t *testing.T) {
	flags := store(t)
	for _, err := range []error{flags.Kill("nope"), flags.Enable("nope"), flags.SetRollout("nope", 5)} {
		if !errors.Is(err, ff.ErrUnknownFlag) {
			t.Error(err)
		}
	}
	if err := flags.SetRollout("new-checkout", 150); !errors.Is(err, ff.ErrBadPercent) {
		t.Error(err)
	}
}

func TestDefineCopiesTheSlices(t *testing.T) {
	flags := ff.New()
	def := ff.NewFlagDefinition("x")
	def.Allowlist = []string{"a"}
	flags.Define(def)
	def.Allowlist[0] = "b"
	if flags.Evaluate("x", ctx("b"), false).Reason == ff.ReasonAllowlist {
		t.Fatal("the caller's slice changed a live flag")
	}
}

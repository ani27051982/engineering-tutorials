// Package featureflags shows feature flags: decide per user, at run time,
// whether a feature is on, and say why.
//
// Shipping code and releasing a feature become two separate steps: the code
// is deployed dark behind a flag, and the flag is opened to testers, a
// country or a percentage of users without another deploy. Evaluation
// follows one fixed order, and the first rule that applies decides:
//
//  1. unknown flag          -> the caller's default   (ReasonUnknownFlag)
//  2. kill switch (off)     -> false                  (ReasonKillSwitch)
//  3. user on the allowlist -> true                   (ReasonAllowlist)
//  4. user on the denylist  -> false                  (ReasonDenylist)
//  5. first attribute rule that matches -> its value  (ReasonRule)
//  6. percentage rollout    -> true                   (ReasonRollout)
//  7. the flag's default value                        (ReasonDefault)
//
// The rollout buckets "<flag>:<user>" with the canary lesson's FNV-1a
// StableBucket, so two flags at 30 % pick different users while each user
// stays put. Behaviour matches fixtures/regression/featureflags.json.
//
// Author: Animesh Kumar Dubey
package featureflags

import (
	"errors"
	"fmt"
	"slices"
	"sync"

	"tutorials/designpatterns/microservices/canary"
)

// Reason says why an evaluation returned its value (the fixture spelling).
type Reason string

// The seven reasons, in evaluation order.
const (
	ReasonKillSwitch  Reason = "kill_switch"
	ReasonAllowlist   Reason = "allowlist"
	ReasonDenylist    Reason = "denylist"
	ReasonRule        Reason = "rule"
	ReasonRollout     Reason = "rollout"
	ReasonDefault     Reason = "default"
	ReasonUnknownFlag Reason = "unknown_flag"
)

// Sentinel errors.
var (
	ErrEmptyName   = errors.New("featureflags: flag name must not be empty")
	ErrDuplicate   = errors.New("featureflags: flag already exists")
	ErrBadPercent  = errors.New("featureflags: rollout percent must be in 0..100")
	ErrUnknownFlag = errors.New("featureflags: unknown flag")
)

// AttributeRule serves Value when the context attribute Attribute equals
// Equals exactly (case-sensitive).
type AttributeRule struct {
	Attribute string
	Equals    string
	Value     bool
}

// FlagDefinition is everything that decides a flag; Enabled false is the
// kill switch.
//
// Go's zero value of Enabled is false, which would define every flag killed,
// so build definitions with NewFlagDefinition (Enabled true) or set Enabled
// explicitly.
type FlagDefinition struct {
	Name           string
	Enabled        bool
	DefaultValue   bool
	Allowlist      []string
	Denylist       []string
	Rules          []AttributeRule
	RolloutPercent int
}

// NewFlagDefinition returns an enabled flag named name with every other
// field at its default (false, no lists, no rules, 0 %).
func NewFlagDefinition(name string) FlagDefinition {
	return FlagDefinition{Name: name, Enabled: true}
}

// EvaluationContext is who is asking: a user id ("" = anonymous) and
// attributes such as country.
type EvaluationContext struct {
	UserID     string
	Attributes map[string]string
}

// Evaluation is the decided value and the rule that decided it.
type Evaluation struct {
	Value  bool
	Reason Reason
}

// FeatureFlags is an in-memory flag store, safe for concurrent use.
type FeatureFlags struct {
	mu    sync.RWMutex
	flags map[string]FlagDefinition
}

// New returns an empty store.
func New() *FeatureFlags {
	return &FeatureFlags{flags: make(map[string]FlagDefinition)}
}

func checkPercent(p int) error {
	if p < 0 || p > 100 {
		return fmt.Errorf("%w: %d", ErrBadPercent, p)
	}
	return nil
}

// Define adds a flag. The slices are copied, so the caller may reuse them.
func (f *FeatureFlags) Define(def FlagDefinition) error {
	if def.Name == "" {
		return ErrEmptyName
	}
	if err := checkPercent(def.RolloutPercent); err != nil {
		return err
	}
	def.Allowlist = slices.Clone(def.Allowlist)
	def.Denylist = slices.Clone(def.Denylist)
	def.Rules = slices.Clone(def.Rules)
	f.mu.Lock()
	defer f.mu.Unlock()
	if _, ok := f.flags[def.Name]; ok {
		return fmt.Errorf("%w: %q", ErrDuplicate, def.Name)
	}
	f.flags[def.Name] = def
	return nil
}

// update applies change to an existing flag under the lock.
func (f *FeatureFlags) update(name string, change func(*FlagDefinition) error) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	def, ok := f.flags[name]
	if !ok {
		return fmt.Errorf("%w: %q", ErrUnknownFlag, name)
	}
	if err := change(&def); err != nil {
		return err
	}
	f.flags[name] = def
	return nil
}

// Kill turns the flag off for everybody, whatever the other rules say.
func (f *FeatureFlags) Kill(name string) error {
	return f.update(name, func(d *FlagDefinition) error { d.Enabled = false; return nil })
}

// Enable undoes Kill.
func (f *FeatureFlags) Enable(name string) error {
	return f.update(name, func(d *FlagDefinition) error { d.Enabled = true; return nil })
}

// SetRollout changes the rollout percentage (0..100).
func (f *FeatureFlags) SetRollout(name string, percent int) error {
	return f.update(name, func(d *FlagDefinition) error {
		if err := checkPercent(percent); err != nil {
			return err
		}
		d.RolloutPercent = percent
		return nil
	})
}

// Evaluate decides flag name for ctx. It never fails: an unknown flag gives
// defaultValue, the caller's default.
func (f *FeatureFlags) Evaluate(name string, ctx EvaluationContext, defaultValue bool) Evaluation {
	f.mu.RLock()
	flag, ok := f.flags[name]
	f.mu.RUnlock()
	if !ok {
		// Code may ship before its flag is created (or after it is deleted):
		// the caller's default keeps it working.
		return Evaluation{defaultValue, ReasonUnknownFlag}
	}
	if !flag.Enabled {
		return Evaluation{false, ReasonKillSwitch}
	}
	user := ctx.UserID
	// An anonymous user has no identity to list or to bucket.
	if user != "" && slices.Contains(flag.Allowlist, user) {
		return Evaluation{true, ReasonAllowlist}
	}
	if user != "" && slices.Contains(flag.Denylist, user) {
		return Evaluation{false, ReasonDenylist}
	}
	for _, rule := range flag.Rules {
		// The ok check matters: a missing attribute reads as "" and would
		// otherwise match a rule that compares with "".
		if v, ok := ctx.Attributes[rule.Attribute]; ok && v == rule.Equals {
			return Evaluation{rule.Value, ReasonRule}
		}
	}
	if user != "" && canary.StableBucket(flag.Name+":"+user) < flag.RolloutPercent {
		return Evaluation{true, ReasonRollout}
	}
	return Evaluation{flag.DefaultValue, ReasonDefault}
}

// IsEnabled returns just the value of Evaluate.
func (f *FeatureFlags) IsEnabled(name string, ctx EvaluationContext, defaultValue bool) bool {
	return f.Evaluate(name, ctx, defaultValue).Value
}

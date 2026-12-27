// Package strategy shows the Strategy pattern: how an order total is priced
// (regular, percentage discount, bulk discount) is a family of algorithms
// behind one interface. A Checkout holds one strategy and can swap it at run
// time without any if/else on the pricing rule.
//
// Money is integer cents. Floating point cannot represent 0.10 exactly, so
// float prices drift; integer arithmetic with an explicit rounding rule does
// not. All results match fixtures/regression/strategy.json.
//
// Author: Animesh Kumar Dubey
package strategy

import (
	"errors"
	"fmt"
	"math"
)

// Sentinel errors.
var (
	ErrUnknownStrategy = errors.New("strategy: unknown strategy")
	ErrInvalidParam    = errors.New("strategy: invalid parameter")
	ErrNegativeInput   = errors.New("strategy: price and quantity must be >= 0")
	ErrTotalTooLarge   = errors.New("strategy: total does not fit in an int")
)

// PricingStrategy computes the total for quantity items at unitCents each.
// Implementations may assume that both arguments are >= 0 and that
// unitCents*quantity*100 fits in an int (Checkout checks).
type PricingStrategy interface {
	Total(unitCents, quantity int) int
	// Name identifies the strategy, e.g. "percentage".
	Name() string
}

// Regular charges full price: unit * quantity.
type Regular struct{}

// Total returns unitCents * quantity.
func (Regular) Total(unitCents, quantity int) int { return unitCents * quantity }

// Name returns "regular".
func (Regular) Name() string { return "regular" }

// Percentage takes Percent percent off the whole order.
type Percentage struct {
	percent int
}

// NewPercentage returns a percentage strategy; percent must be in 0..100.
func NewPercentage(percent int) (Percentage, error) {
	if percent < 0 || percent > 100 {
		return Percentage{}, fmt.Errorf("%w: percent %d not in 0..100", ErrInvalidParam, percent)
	}
	return Percentage{percent: percent}, nil
}

// Total rounds half up to the nearest cent using integer maths only:
// (base*(100-p) + 50) / 100. Adding 50 before dividing by 100 turns Go's
// truncating division into "round half up" for non-negative values.
// Example: 333 at 15% off = 28305/100 = 283.05 -> 283.
func (p Percentage) Total(unitCents, quantity int) int {
	base := unitCents * quantity
	return (base*(100-p.percent) + 50) / 100
}

// Name returns "percentage".
func (Percentage) Name() string { return "percentage" }

// Bulk takes DiscountCents off every unit once quantity reaches Threshold.
type Bulk struct {
	threshold     int
	discountCents int
}

// NewBulk returns a bulk strategy; threshold >= 1 and discount >= 0.
func NewBulk(threshold, discountCents int) (Bulk, error) {
	if threshold < 1 || discountCents < 0 {
		return Bulk{}, fmt.Errorf("%w: threshold %d, discount %d", ErrInvalidParam, threshold, discountCents)
	}
	return Bulk{threshold: threshold, discountCents: discountCents}, nil
}

// Total applies the per-unit discount when quantity >= threshold. The unit
// price never drops below zero: a discount larger than the price is free,
// not a payout.
func (b Bulk) Total(unitCents, quantity int) int {
	if quantity < b.threshold {
		return unitCents * quantity
	}
	return max(unitCents-b.discountCents, 0) * quantity
}

// Name returns "bulk".
func (Bulk) Name() string { return "bulk" }

// FromConfig builds a strategy by name with integer params, the shape used
// by configuration files and by the shared fixtures:
//
//	regular    {}
//	percentage {"percent": p}
//	bulk       {"threshold": n, "discount_cents": d}
func FromConfig(name string, params map[string]int) (PricingStrategy, error) {
	need := func(key string) (int, error) {
		v, ok := params[key]
		if !ok {
			return 0, fmt.Errorf("%w: %s needs %q", ErrInvalidParam, name, key)
		}
		return v, nil
	}
	switch name {
	case "regular":
		return Regular{}, nil
	case "percentage":
		p, err := need("percent")
		if err != nil {
			return nil, err
		}
		return NewPercentage(p)
	case "bulk":
		th, err := need("threshold")
		if err != nil {
			return nil, err
		}
		d, err := need("discount_cents")
		if err != nil {
			return nil, err
		}
		return NewBulk(th, d)
	}
	return nil, fmt.Errorf("%w: %q", ErrUnknownStrategy, name)
}

// Checkout is the context: it delegates pricing to its current strategy.
type Checkout struct {
	strategy PricingStrategy
}

// NewCheckout returns a checkout using s (Regular if s is nil).
func NewCheckout(s PricingStrategy) *Checkout {
	c := &Checkout{}
	c.SetStrategy(s)
	return c
}

// SetStrategy swaps the pricing rule at run time (Regular if s is nil).
func (c *Checkout) SetStrategy(s PricingStrategy) {
	if s == nil {
		s = Regular{}
	}
	c.strategy = s
}

// Strategy returns the current strategy.
func (c *Checkout) Strategy() PricingStrategy { return c.strategy }

// Quote prices quantity items at unitCents each with the current strategy.
func (c *Checkout) Quote(unitCents, quantity int) (int, error) {
	if unitCents < 0 || quantity < 0 {
		return 0, ErrNegativeInput
	}
	// Go's int wraps around silently, which would turn a huge order into a
	// wrong, possibly negative price. 100 is the largest factor a percentage uses.
	if quantity > 0 && unitCents > (math.MaxInt-50)/100/quantity {
		return 0, fmt.Errorf("%w: %d x %d", ErrTotalTooLarge, quantity, unitCents)
	}
	return c.strategy.Total(unitCents, quantity), nil
}

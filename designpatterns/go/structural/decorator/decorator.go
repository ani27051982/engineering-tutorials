// Package decorator shows the Decorator pattern with the classic coffee shop:
// a Beverage is wrapped by any number of add-ons, each of which is itself a
// Beverage that adds its price and its name to the one it wraps. New add-ons
// need no change to existing types, and add-ons combine freely (even twice).
//
// Prices are integer cents and match fixtures/regression/decorator.json.
//
// Author: Animesh Kumar Dubey
package decorator

import (
	"errors"
	"fmt"
)

// ErrUnknownItem is returned by Order for a base or add-on not on the menu.
var ErrUnknownItem = errors.New("decorator: unknown menu item")

// Beverage is the component interface shared by drinks and add-ons.
type Beverage interface {
	// Cost returns the price in cents.
	Cost() int
	// Description lists the drink and its add-ons, e.g. "Espresso, Milk".
	Description() string
}

// Menu prices in cents.
const (
	EspressoCents   = 200
	HouseBlendCents = 150
	MilkCents       = 50
	SugarCents      = 20
	WhipCents       = 70
)

// Espresso is a concrete base beverage.
type Espresso struct{}

// Cost returns EspressoCents.
func (Espresso) Cost() int { return EspressoCents }

// Description returns "Espresso".
func (Espresso) Description() string { return "Espresso" }

// HouseBlend is a concrete base beverage.
type HouseBlend struct{}

// Cost returns HouseBlendCents.
func (HouseBlend) Cost() int { return HouseBlendCents }

// Description returns "House Blend".
func (HouseBlend) Description() string { return "House Blend" }

// addOn is the single decorator type. Every add-on has the same behaviour
// (add a price, append a name), so one struct with data replaces a separate
// type per add-on. The wrapped Beverage is the "component" it decorates.
type addOn struct {
	inner Beverage
	name  string
	cents int
}

// Cost is the wrapped cost plus this add-on: the recursion ends at the base.
func (a addOn) Cost() int { return a.inner.Cost() + a.cents }

// Description appends this add-on's name, so names read in wrapping order.
func (a addOn) Description() string { return a.inner.Description() + ", " + a.name }

// WithMilk wraps b with milk.
func WithMilk(b Beverage) Beverage { return addOn{inner: b, name: "Milk", cents: MilkCents} }

// WithSugar wraps b with sugar.
func WithSugar(b Beverage) Beverage { return addOn{inner: b, name: "Sugar", cents: SugarCents} }

// WithWhip wraps b with whipped cream.
func WithWhip(b Beverage) Beverage { return addOn{inner: b, name: "Whip", cents: WhipCents} }

// bases and addOns map menu keys (as used in the fixture) to constructors.
var (
	bases = map[string]func() Beverage{
		"espresso":    func() Beverage { return Espresso{} },
		"house_blend": func() Beverage { return HouseBlend{} },
	}
	addOns = map[string]func(Beverage) Beverage{
		"milk":  WithMilk,
		"sugar": WithSugar,
		"whip":  WithWhip,
	}
)

// Order builds a beverage from menu keys, applying add-ons in the given
// order. Example: Order("espresso", "milk") costs 250 and reads
// "Espresso, Milk".
func Order(base string, addons ...string) (Beverage, error) {
	mk, ok := bases[base]
	if !ok {
		return nil, fmt.Errorf("%w: base %q", ErrUnknownItem, base)
	}
	b := mk()
	for _, name := range addons {
		wrap, ok := addOns[name]
		if !ok {
			return nil, fmt.Errorf("%w: add-on %q", ErrUnknownItem, name)
		}
		b = wrap(b)
	}
	return b, nil
}

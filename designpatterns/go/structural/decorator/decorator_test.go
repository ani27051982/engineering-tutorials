// Unit tests for decorator.go in the decorator package.
//
// Author: Animesh Kumar Dubey

package decorator_test

import (
	"errors"
	"testing"

	"tutorials/designpatterns/structural/decorator"
)

func TestBaseBeverages(t *testing.T) {
	if b := (decorator.Espresso{}); b.Cost() != 200 || b.Description() != "Espresso" {
		t.Fatalf("espresso: %d %q", b.Cost(), b.Description())
	}
	if b := (decorator.HouseBlend{}); b.Cost() != 150 || b.Description() != "House Blend" {
		t.Fatalf("house blend: %d %q", b.Cost(), b.Description())
	}
}

func TestWrappingByHand(t *testing.T) {
	b := decorator.WithWhip(decorator.WithSugar(decorator.WithMilk(decorator.HouseBlend{})))
	if b.Cost() != 290 {
		t.Fatalf("cost = %d", b.Cost())
	}
	if b.Description() != "House Blend, Milk, Sugar, Whip" {
		t.Fatalf("description = %q", b.Description())
	}
}

func TestSameAddOnTwice(t *testing.T) {
	b, err := decorator.Order("espresso", "whip", "whip")
	if err != nil || b.Cost() != 340 || b.Description() != "Espresso, Whip, Whip" {
		t.Fatalf("%v %d %q", err, b.Cost(), b.Description())
	}
}

func TestDecoratorDoesNotChangeWrappedValue(t *testing.T) {
	base := decorator.Beverage(decorator.Espresso{})
	_ = decorator.WithMilk(base)
	if base.Cost() != 200 {
		t.Fatal("wrapping changed the inner beverage")
	}
}

func TestOrderUnknownItems(t *testing.T) {
	if _, err := decorator.Order("latte"); !errors.Is(err, decorator.ErrUnknownItem) {
		t.Fatalf("unknown base: err = %v", err)
	}
	if _, err := decorator.Order("espresso", "caramel"); !errors.Is(err, decorator.ErrUnknownItem) {
		t.Fatalf("unknown add-on: err = %v", err)
	}
}

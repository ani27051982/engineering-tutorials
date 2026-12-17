//go:build integration

// Integration tests: expression rules.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"errors"
	"fmt"
	"reflect"
	"testing"

	"tutorials/designpatterns/behavioral/interpreter"
	"tutorials/designpatterns/behavioral/strategy"
	"tutorials/designpatterns/behavioral/visitor"
)

// Interpreter expressions as Strategy pricing rules and inside a new Visitor.
//
// expressionPricing adapts a parsed rule over `unit` and `qty` to the
// strategy lesson's PricingStrategy, so a rule written as text in a config
// file drops into the existing Checkout. expressionShipping is a new cart
// operation (no item type changes) whose per-kind rules are expressions over
// `price` and `weight`.

// expressionPricing is a PricingStrategy whose formula is an interpreted
// expression. PricingStrategy.Total cannot return an error, so the rule is
// checked when it is loaded: it must parse and may only use unit and qty.
// What is left (a division by zero for some input) is kept in err.
type expressionPricing struct {
	rule interpreter.Expression
	err  error
}

func newExpressionPricing(source string) (*expressionPricing, error) {
	rule, err := interpreter.Parse(source)
	if err != nil {
		return nil, err
	}
	if err := onlyVariables(rule, "unit", "qty"); err != nil {
		return nil, err
	}
	return &expressionPricing{rule: rule}, nil
}

// onlyVariables walks the tree with a type switch: the node types are plain
// exported structs, so a caller can inspect a rule before it ever runs.
func onlyVariables(e interpreter.Expression, allowed ...string) error {
	switch n := e.(type) {
	case interpreter.Variable:
		for _, a := range allowed {
			if n.Name == a {
				return nil
			}
		}
		return fmt.Errorf("%w: %q", interpreter.ErrUnknownVariable, n.Name)
	case interpreter.Negate:
		return onlyVariables(n.Operand, allowed...)
	case interpreter.Add:
		return errors.Join(onlyVariables(n.Left, allowed...), onlyVariables(n.Right, allowed...))
	case interpreter.Subtract:
		return errors.Join(onlyVariables(n.Left, allowed...), onlyVariables(n.Right, allowed...))
	case interpreter.Multiply:
		return errors.Join(onlyVariables(n.Left, allowed...), onlyVariables(n.Right, allowed...))
	case interpreter.Divide:
		return errors.Join(onlyVariables(n.Left, allowed...), onlyVariables(n.Right, allowed...))
	}
	return nil // Number
}

func (p *expressionPricing) Total(unitCents, quantity int) int {
	v, err := p.rule.Eval(map[string]int64{"unit": int64(unitCents), "qty": int64(quantity)})
	if err != nil && p.err == nil {
		p.err = err
	}
	return int(v)
}

func (p *expressionPricing) Name() string { return "expression" }

func quote(t *testing.T, c *strategy.Checkout, unit, qty int) int {
	t.Helper()
	total, err := c.Quote(unit, qty)
	if err != nil {
		t.Fatal(err)
	}
	return total
}

func TestExpressionRuleIsADropInPricingStrategy(t *testing.T) {
	everyTenthFree, err := newExpressionPricing("unit * qty - qty / 10 * unit")
	if err != nil {
		t.Fatal(err)
	}
	c := strategy.NewCheckout(everyTenthFree)
	if got := quote(t, c, 1000, 25); got != 23000 { // 25 units, 2 free
		t.Fatalf("25 units = %d", got)
	}
	if got := quote(t, c, 1000, 9); got != 9000 {
		t.Fatalf("9 units = %d", got)
	}
	pct, _ := strategy.NewPercentage(10)
	c.SetStrategy(pct)
	if got := quote(t, c, 1000, 25); got != 22500 {
		t.Fatalf("percentage = %d", got)
	}
	if everyTenthFree.err != nil {
		t.Fatal(everyTenthFree.err)
	}
}

func TestExpressionMatchesBuiltInBulkAboveThreshold(t *testing.T) {
	asText, err := newExpressionPricing("(unit - 100) * qty")
	if err != nil {
		t.Fatal(err)
	}
	bulk, _ := strategy.NewBulk(10, 100)
	for _, qty := range []int{10, 11, 50} {
		if a, b := quote(t, strategy.NewCheckout(asText), 1000, qty), quote(t, strategy.NewCheckout(bulk), 1000, qty); a != b {
			t.Fatalf("qty %d: expression %d, bulk %d", qty, a, b)
		}
	}
}

func TestBadPricingRuleIsRejectedWhenLoaded(t *testing.T) {
	if _, err := newExpressionPricing("unit * * qty"); !errors.Is(err, interpreter.ErrSyntax) {
		t.Fatalf("syntax: %v", err)
	}
	if _, err := newExpressionPricing("unit * quantity"); !errors.Is(err, interpreter.ErrUnknownVariable) {
		t.Fatalf("variable: %v", err)
	}
}

// expressionShipping charges shipping from per-kind expression rules over
// price and weight. It is a new visitor: no item type changed.
type expressionShipping struct {
	rules   map[string]interpreter.Expression
	perItem []int64
	err     error
}

func newExpressionShipping(t *testing.T, rules map[string]string) *expressionShipping {
	t.Helper()
	v := &expressionShipping{rules: map[string]interpreter.Expression{}}
	for kind, src := range rules {
		e, err := interpreter.Parse(src)
		if err != nil {
			t.Fatal(err)
		}
		v.rules[kind] = e
	}
	return v
}

func (v *expressionShipping) charge(kind string, it visitor.CartItem) {
	amount, err := v.rules[kind].Eval(map[string]int64{"price": it.PriceCents(), "weight": it.WeightGrams()})
	if err != nil && v.err == nil {
		v.err = err
	}
	v.perItem = append(v.perItem, amount)
}

func (v *expressionShipping) VisitBook(b visitor.Book)               { v.charge("book", b) }
func (v *expressionShipping) VisitElectronics(e visitor.Electronics) { v.charge("electronics", e) }
func (v *expressionShipping) VisitFood(f visitor.Food)               { v.charge("food", f) }

func TestShippingRulesAsExpressionsInANewVisitor(t *testing.T) {
	cart := sampleCart(t)
	promo := newExpressionShipping(t, map[string]string{
		"book":        "199 + weight / 1000 * 100",
		"electronics": "price / 100 + 300",
		"food":        "weight / 100 * 30",
	})
	standard := &visitor.ShippingVisitor{}
	cart.Accept(promo)
	cart.Accept(standard)
	if promo.err != nil {
		t.Fatal(promo.err)
	}
	if !reflect.DeepEqual(promo.perItem, []int64{199, 349, 300}) {
		t.Fatalf("promo = %v", promo.perItem)
	}
	if !reflect.DeepEqual(standard.PerItemCents(), []int64{199, 599, 250}) {
		t.Fatalf("standard = %v", standard.PerItemCents())
	}
	var promoTotal int64
	for _, v := range promo.perItem {
		promoTotal += v
	}
	if promoTotal-standard.TotalCents() != -200 {
		t.Fatalf("difference = %d", promoTotal-standard.TotalCents())
	}
}

//go:build integration

// Integration tests: checkout flow.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"fmt"
	"testing"

	"tutorials/designpatterns/behavioral/strategy"
	"tutorials/designpatterns/creational/builder"
	"tutorials/designpatterns/creational/factorymethod"
	"tutorials/designpatterns/structural/decorator"
)

// TestCoffeeCheckoutFlow composes four patterns in one small flow:
// decorator (build the drink), strategy (price the order), builder (the
// HTTP request that would call a payment API) and factory method (notify
// the customer on the channel they chose).
func TestCoffeeCheckoutFlow(t *testing.T) {
	// Decorator: house blend + milk + whip = 150 + 50 + 70 = 270 cents.
	drink, err := decorator.Order("house_blend", "milk", "whip")
	if err != nil {
		t.Fatal(err)
	}

	// Strategy: an office orders 12 cups; bulk takes 20 cents off each.
	bulk, err := strategy.FromConfig("bulk", map[string]int{"threshold": 10, "discount_cents": 20})
	if err != nil {
		t.Fatal(err)
	}
	checkout := strategy.NewCheckout(bulk)
	total, err := checkout.Quote(drink.Cost(), 12)
	if err != nil {
		t.Fatal(err)
	}
	if total != (270-20)*12 {
		t.Fatalf("total = %d", total)
	}

	// Builder: the payment request is validated before it could be sent.
	req, err := builder.NewRequest().
		Method("POST").
		URL("https://payments.example.com/charges").
		Header("Content-Type", "application/json").
		Body(fmt.Sprintf(`{"amount_cents":%d,"item":%q}`, total, drink.Description())).
		Build()
	if err != nil {
		t.Fatal(err)
	}
	wantBody := `{"amount_cents":3000,"item":"House Blend, Milk, Whip"}`
	if req.Body() != wantBody {
		t.Fatalf("body = %s", req.Body())
	}

	// Factory method: the receipt goes out on the customer's channel.
	notifier, err := factorymethod.NewFactory().Create("sms")
	if err != nil {
		t.Fatal(err)
	}
	receipt, err := notifier.Send("+15550100", fmt.Sprintf("Paid %d cents for 12 x %s", total, drink.Description()))
	if err != nil {
		t.Fatal(err)
	}
	if receipt != "sms to +15550100: Paid 3000 cents for 12 x House Blend, Milk, Whip" {
		t.Fatalf("receipt = %q", receipt)
	}

	// Swapping the strategy changes the price and nothing else.
	checkout.SetStrategy(strategy.Regular{})
	if regular, _ := checkout.Quote(drink.Cost(), 12); regular != 3240 {
		t.Fatalf("regular = %d", regular)
	}
}

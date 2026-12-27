// Unit tests for facade.go in the facade package.
//
// Author: Animesh Kumar Dubey

package facade_test

import (
	"errors"
	"math"
	"testing"

	"tutorials/designpatterns/structural/facade"
)

func setup() *facade.OrderFacade {
	inv := facade.NewInventory()
	inv.AddProduct("book", 1500, 10)
	pay := facade.NewPayment()
	pay.Deposit("ada", 5000)
	return facade.NewOrderFacade(inv, pay, facade.NewShipping())
}

func TestPlaceOrderHappyPath(t *testing.T) {
	f := setup()
	r, err := f.PlaceOrder("ada", "book", 2, "1 Main St")
	if err != nil {
		t.Fatal(err)
	}
	want := facade.Receipt{TotalCents: 3000, TransactionID: "tx-1", TrackingID: "ship-1"}
	if r != want {
		t.Fatalf("receipt = %+v, want %+v", r, want)
	}
	if f.Inventory.Available("book") != 8 || f.Payment.Balance("ada") != 2000 || f.Shipping.ActiveShipments() != 1 {
		t.Fatal("subsystems not updated")
	}
}

func TestPaymentFailureReleasesStock(t *testing.T) {
	f := setup()
	_, err := f.PlaceOrder("ada", "book", 4, "1 Main St") // 6000 > 5000
	if !errors.Is(err, facade.ErrInsufficientFunds) {
		t.Fatalf("err = %v", err)
	}
	if f.Inventory.Available("book") != 10 || f.Payment.Balance("ada") != 5000 {
		t.Fatal("stock or balance not restored")
	}
}

func TestShippingFailureRefundsAndReleases(t *testing.T) {
	f := setup()
	_, err := f.PlaceOrder("ada", "book", 1, "   ")
	if !errors.Is(err, facade.ErrInvalidAddress) {
		t.Fatalf("err = %v", err)
	}
	if f.Inventory.Available("book") != 10 || f.Payment.Balance("ada") != 5000 || f.Shipping.ActiveShipments() != 0 {
		t.Fatal("compensation incomplete")
	}
}

func TestInventoryErrors(t *testing.T) {
	f := setup()
	if _, err := f.PlaceOrder("ada", "pen", 1, "x"); !errors.Is(err, facade.ErrUnknownSKU) {
		t.Fatalf("unknown sku: %v", err)
	}
	if _, err := f.PlaceOrder("ada", "book", 11, "x"); !errors.Is(err, facade.ErrOutOfStock) {
		t.Fatalf("out of stock: %v", err)
	}
	if _, err := f.PlaceOrder("ada", "book", 0, "x"); !errors.Is(err, facade.ErrInvalidQuantity) {
		t.Fatalf("zero qty: %v", err)
	}
}

func TestNegativePriceIsNotPaidOutToTheCustomer(t *testing.T) {
	f := setup()
	f.Inventory.AddProduct("typo", -500, 3)
	if _, err := f.PlaceOrder("ada", "typo", 2, "1 Main St"); !errors.Is(err, facade.ErrInvalidAmount) {
		t.Fatalf("err = %v", err)
	}
	if f.Inventory.Available("typo") != 3 || f.Payment.Balance("ada") != 5000 {
		t.Fatalf("stock %d, balance %d", f.Inventory.Available("typo"), f.Payment.Balance("ada"))
	}
}

func TestSubsystemCompensationsAreStrict(t *testing.T) {
	pay := facade.NewPayment()
	pay.Deposit("bob", 100)
	tx, _ := pay.Charge("bob", 60)
	if err := pay.Refund(tx); err != nil {
		t.Fatal(err)
	}
	if err := pay.Refund(tx); !errors.Is(err, facade.ErrAlreadyRefunded) {
		t.Fatalf("double refund: %v", err)
	}
	if pay.Balance("bob") != 100 {
		t.Fatalf("balance = %d", pay.Balance("bob"))
	}
	if err := pay.Refund("tx-99"); !errors.Is(err, facade.ErrUnknownTransaction) {
		t.Fatalf("unknown tx: %v", err)
	}
	ship := facade.NewShipping()
	id, _ := ship.Ship("x")
	if err := ship.Cancel(id); err != nil || ship.ActiveShipments() != 0 {
		t.Fatal("cancel failed")
	}
	if err := ship.Cancel(id); !errors.Is(err, facade.ErrUnknownShipment) {
		t.Fatalf("double cancel: %v", err)
	}
}

func TestTotalThatDoesNotFitIsRefusedNotUndercharged(t *testing.T) {
	f := setup()
	f.Inventory.AddProduct("yacht", math.MaxInt/2+1, 10)
	// 4 x 2^62 is exactly 2^64, which wraps around to 0.
	if _, err := f.PlaceOrder("ada", "yacht", 4, "1 Main St"); !errors.Is(err, facade.ErrInvalidAmount) {
		t.Fatalf("err = %v", err)
	}
	if f.Inventory.Available("yacht") != 10 || f.Payment.Balance("ada") != 5000 {
		t.Fatalf("stock %d, balance %d", f.Inventory.Available("yacht"), f.Payment.Balance("ada"))
	}
}

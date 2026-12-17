//go:build integration

// Integration tests: saga facade.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"errors"
	"reflect"
	"testing"

	"tutorials/designpatterns/microservices/saga"
	"tutorials/designpatterns/structural/facade"
)

// orderSaga builds a saga whose steps call the facade's subsystems directly,
// the distributed version of what OrderFacade.PlaceOrder does in-process.
func orderSaga(inv *facade.Inventory, pay *facade.Payment, ship *facade.Shipping,
	customer, sku string, qty int, address string) *saga.Saga {
	var txID, tracking string
	price, _ := inv.Price(sku)
	return saga.New().
		Add("reserve_stock",
			func() error { return inv.Reserve(sku, qty) },
			func() error { return inv.Release(sku, qty) }).
		Add("charge_card",
			func() (err error) { txID, err = pay.Charge(customer, price*qty); return err },
			func() error { return pay.Refund(txID) }).
		Add("ship",
			func() (err error) { tracking, err = ship.Ship(address); return err },
			func() error { return ship.Cancel(tracking) })
}

func subsystems() (*facade.Inventory, *facade.Payment, *facade.Shipping) {
	inv := facade.NewInventory()
	inv.AddProduct("lamp", 4000, 5)
	pay := facade.NewPayment()
	pay.Deposit("ada", 10000)
	pay.Deposit("bob", 1000)
	return inv, pay, facade.NewShipping()
}

func TestSagaOverFacadeSubsystemsCompletes(t *testing.T) {
	inv, pay, ship := subsystems()
	r := orderSaga(inv, pay, ship, "ada", "lamp", 2, "1 Main St").Run()
	if r.Status != saga.Completed {
		t.Fatalf("result = %+v", r)
	}
	if inv.Available("lamp") != 3 || pay.Balance("ada") != 2000 || ship.ActiveShipments() != 1 {
		t.Fatal("subsystems not updated")
	}
}

func TestSagaPaymentFailureRestoresStock(t *testing.T) {
	inv, pay, ship := subsystems()
	r := orderSaga(inv, pay, ship, "bob", "lamp", 2, "2 Side St").Run()
	if r.Status != saga.Compensated || !errors.Is(r.Err, facade.ErrInsufficientFunds) {
		t.Fatalf("result = %+v", r)
	}
	want := []string{"do:reserve_stock", "fail:charge_card", "undo:reserve_stock"}
	if !reflect.DeepEqual(r.Log, want) {
		t.Fatalf("log = %v", r.Log)
	}
	if inv.Available("lamp") != 5 || pay.Balance("bob") != 1000 || ship.ActiveShipments() != 0 {
		t.Fatal("compensation did not restore the subsystems")
	}
}

func TestSagaShippingFailureRefundsAndRestocks(t *testing.T) {
	inv, pay, ship := subsystems()
	r := orderSaga(inv, pay, ship, "ada", "lamp", 1, "").Run()
	want := []string{"do:reserve_stock", "do:charge_card", "fail:ship", "undo:charge_card", "undo:reserve_stock"}
	if r.Status != saga.Compensated || !reflect.DeepEqual(r.Log, want) {
		t.Fatalf("result = %+v", r)
	}
	if inv.Available("lamp") != 5 || pay.Balance("ada") != 10000 {
		t.Fatal("not restored")
	}
}

// The saga and the facade must agree: both leave the same end state.
func TestSagaAndFacadeAgree(t *testing.T) {
	inv1, pay1, ship1 := subsystems()
	_, ferr := facade.NewOrderFacade(inv1, pay1, ship1).PlaceOrder("bob", "lamp", 2, "x")
	inv2, pay2, ship2 := subsystems()
	r := orderSaga(inv2, pay2, ship2, "bob", "lamp", 2, "x").Run()
	if (ferr == nil) != (r.Status == saga.Completed) {
		t.Fatalf("facade err = %v, saga = %s", ferr, r.Status)
	}
	if inv1.Available("lamp") != inv2.Available("lamp") || pay1.Balance("bob") != pay2.Balance("bob") {
		t.Fatal("end states differ")
	}
}

// Unit tests for databaseperservice.go in the databaseperservice package.
//
// Author: Animesh Kumar Dubey

package databaseperservice_test

import (
	"errors"
	"testing"

	dps "tutorials/designpatterns/microservices/databaseperservice"
)

func setup(t *testing.T, limit int) (*dps.CustomerService, *dps.OrderService) {
	t.Helper()
	customers := dps.NewCustomerService()
	if err := customers.RegisterCustomer("c1", limit); err != nil {
		t.Fatal(err)
	}
	return customers, dps.NewOrderService(customers)
}

func credit(t *testing.T, c *dps.CustomerService, id string) int {
	t.Helper()
	v, err := c.AvailableCredit(id)
	if err != nil {
		t.Fatal(err)
	}
	return v
}

func TestPlaceOrderReservesCreditThroughTheCustomerAPI(t *testing.T) {
	customers, orders := setup(t, 10000)
	order, err := orders.PlaceOrder("o1", "c1", 6000)
	if err != nil {
		t.Fatal(err)
	}
	if want := (dps.Order{OrderID: "o1", CustomerID: "c1", AmountCents: 6000, Status: dps.Placed}); order != want {
		t.Fatalf("order = %+v", order)
	}
	if got := credit(t, customers, "c1"); got != 4000 {
		t.Fatalf("available = %d", got)
	}
}

func TestReservingExactlyTheAvailableCreditIsAllowed(t *testing.T) {
	customers, orders := setup(t, 5000)
	if _, err := orders.PlaceOrder("o1", "c1", 5000); err != nil {
		t.Fatal(err)
	}
	if got := credit(t, customers, "c1"); got != 0 {
		t.Fatalf("available = %d", got)
	}
}

func TestCreditExceededStoresNothing(t *testing.T) {
	customers, orders := setup(t, 5000)
	if _, err := orders.PlaceOrder("o1", "c1", 5001); !errors.Is(err, dps.ErrCreditLimitExceeded) {
		t.Fatalf("err = %v", err)
	}
	if _, ok := orders.GetOrder("o1"); ok {
		t.Fatal("order stored")
	}
	if got := credit(t, customers, "c1"); got != 5000 {
		t.Fatalf("available = %d", got)
	}
}

func TestUnknownCustomerIsRejectedEverywhere(t *testing.T) {
	customers, orders := setup(t, 100)
	if _, err := orders.PlaceOrder("o1", "ghost", 1); !errors.Is(err, dps.ErrUnknownCustomer) {
		t.Fatalf("place: %v", err)
	}
	if _, err := customers.AvailableCredit("ghost"); !errors.Is(err, dps.ErrUnknownCustomer) {
		t.Fatalf("available: %v", err)
	}
	if _, err := customers.ReleaseCredit("ghost", "o1"); !errors.Is(err, dps.ErrUnknownCustomer) {
		t.Fatalf("release: %v", err)
	}
	if _, ok := orders.GetOrder("o1"); ok {
		t.Fatal("order stored")
	}
}

func TestCancelReleasesCreditAndCannotRepeat(t *testing.T) {
	customers, orders := setup(t, 10000)
	orders.PlaceOrder("o1", "c1", 3000)
	if err := orders.CancelOrder("o1"); err != nil {
		t.Fatal(err)
	}
	if s, _ := orders.OrderStatus("o1"); s != dps.Cancelled {
		t.Fatalf("status = %s", s)
	}
	if got := credit(t, customers, "c1"); got != 10000 {
		t.Fatalf("available = %d", got)
	}
	if err := orders.CancelOrder("o1"); !errors.Is(err, dps.ErrInvalidState) {
		t.Fatalf("second cancel: %v", err)
	}
	if err := orders.CancelOrder("o9"); !errors.Is(err, dps.ErrUnknownOrder) {
		t.Fatalf("unknown cancel: %v", err)
	}
	if _, err := orders.OrderStatus("o9"); !errors.Is(err, dps.ErrUnknownOrder) {
		t.Fatalf("unknown status: %v", err)
	}
}

func TestInvalidArguments(t *testing.T) {
	customers, orders := setup(t, 1000)
	for _, amount := range []int{0, -1} {
		if _, err := orders.PlaceOrder("o1", "c1", amount); !errors.Is(err, dps.ErrInvalidArgument) {
			t.Fatalf("place %d: %v", amount, err)
		}
		if err := customers.ReserveCredit("c1", "r1", amount); !errors.Is(err, dps.ErrInvalidArgument) {
			t.Fatalf("reserve %d: %v", amount, err)
		}
	}
	orders.PlaceOrder("o1", "c1", 100)
	orders.CancelOrder("o1")
	if _, err := orders.PlaceOrder("o1", "c1", 100); !errors.Is(err, dps.ErrInvalidArgument) {
		t.Fatalf("reused id: %v", err)
	}
	if err := customers.RegisterCustomer("c1", 5); !errors.Is(err, dps.ErrInvalidArgument) {
		t.Fatalf("duplicate customer: %v", err)
	}
	if err := customers.RegisterCustomer("c2", -1); !errors.Is(err, dps.ErrInvalidArgument) {
		t.Fatalf("negative limit: %v", err)
	}
	if err := customers.RegisterCustomer("c3", 0); err != nil {
		t.Fatalf("zero limit: %v", err)
	}
}

func TestReservationIDCannotBeReusedUntilReleased(t *testing.T) {
	customers, _ := setup(t, 1000)
	customers.ReserveCredit("c1", "r1", 100)
	if err := customers.ReserveCredit("c1", "r1", 100); !errors.Is(err, dps.ErrInvalidArgument) {
		t.Fatalf("err = %v", err)
	}
	if ok, _ := customers.ReleaseCredit("c1", "r1"); !ok {
		t.Fatal("first release returned false")
	}
	if ok, _ := customers.ReleaseCredit("c1", "r1"); ok {
		t.Fatal("second release returned true")
	}
	if err := customers.ReserveCredit("c1", "r1", 100); err != nil {
		t.Fatal(err)
	}
}

func TestSharedDatabaseLetsTheOrderServiceOverCommit(t *testing.T) {
	db := dps.NewSharedDatabase()
	db.Customers["c1"] = &dps.SharedCustomerRow{CreditLimitCents: 10000}
	orders := dps.NewSharedDatabaseOrderService(db)
	orders.PlaceOrder("o1", "c1", 6000)
	orders.PlaceOrder("o2", "c1", 6000)
	if !db.OverCommitted("c1") {
		t.Fatal("expected over-commit")
	}
	if err := orders.PlaceOrder("o3", "c1", 10001); !errors.Is(err, dps.ErrCreditLimitExceeded) {
		t.Fatalf("err = %v", err)
	}
}

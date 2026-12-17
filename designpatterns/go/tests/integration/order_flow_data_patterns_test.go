//go:build integration

// Integration tests: order flow data patterns.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"errors"
	"fmt"
	"reflect"
	"strconv"
	"strings"
	"testing"

	"tutorials/designpatterns/microservices/cqrs"
	dps "tutorials/designpatterns/microservices/databaseperservice"
	dlq "tutorials/designpatterns/microservices/deadletterqueue"
	es "tutorials/designpatterns/microservices/eventsourcing"
	ic "tutorials/designpatterns/microservices/idempotentconsumer"
)

// orderPlaced is the order service's event, kept in the event store.
type orderPlaced struct {
	OrderID     string
	CustomerID  string
	AmountCents int
	SKU         string
}

// shop wires every data pattern together in memory: database per service ->
// event-sourced store -> work queue with a DLQ -> idempotent consumer -> CQRS
// read model.
type shop struct {
	customers *dps.CustomerService
	orders    *dps.OrderService
	events    *es.EventStore
	catalog   *cqrs.CatalogWriteModel
	view      *cqrs.ProductListView
	projector *cqrs.CatalogProjector
	billing   *ic.IdempotentMessageConsumer
	queue     *dlq.WorkQueue
	dead      *dlq.DeadLetterQueue
	consumer  *dlq.RetryingConsumer
	relayed   int
}

func newShop(t *testing.T) *shop {
	t.Helper()
	s := &shop{
		customers: dps.NewCustomerService(),
		events:    es.NewEventStore(),
		catalog:   cqrs.NewCatalogWriteModel(),
		view:      cqrs.NewProductListView(),
		queue:     dlq.NewWorkQueue(),
		dead:      dlq.NewDeadLetterQueue(),
	}
	s.customers.RegisterCustomer("c1", 10000)
	s.customers.RegisterCustomer("c2", 3000)
	s.orders = dps.NewOrderService(s.customers)
	s.projector = cqrs.NewCatalogProjector(s.catalog, s.view)
	s.catalog.CreateProduct("sku-1", "Mug", "kitchen", 1200)
	s.catalog.AdjustStock("sku-1", 2)
	s.catalog.CreateProduct("sku-2", "Lamp", "living", 4000)
	s.catalog.AdjustStock("sku-2", 1)
	s.projector.Project()

	var err error
	s.billing, err = ic.New(func(m ic.Message, tx *ic.ConsumerTransaction) error {
		parts := strings.Split(m.Body, ":")
		amount, _ := strconv.Atoi(parts[1])
		tx.Put(parts[0], tx.Get(parts[0])+amount)
		// Last write of the handler: an unknown product fails here and the
		// billing write above is rolled back with it.
		return s.catalog.AdjustStock(parts[2], -1)
	}, func() int64 { return 0 }, 60000)
	if err != nil {
		t.Fatal(err)
	}
	s.consumer, err = dlq.NewRetryingConsumer(s.queue, s.dead, func(m dlq.QueueMessage) error {
		_, err := s.billing.Handle(ic.Message{MessageID: m.MessageID, Body: m.Body})
		return err
	}, 2)
	if err != nil {
		t.Fatal(err)
	}
	return s
}

func (s *shop) place(orderID, customerID string, amount int, sku string) error {
	if _, err := s.orders.PlaceOrder(orderID, customerID, amount); err != nil {
		return err
	}
	_, err := s.events.Append("order-"+orderID, 0, []any{orderPlaced{orderID, customerID, amount, sku}})
	return err
}

// relay publishes every event not yet relayed; duplicateFirst publishes the
// first one twice, as an at-least-once broker may.
func (s *shop) relay(duplicateFirst bool) {
	for i, r := range s.events.ReadAll(s.relayed) {
		e := r.Event.(orderPlaced)
		body := fmt.Sprintf("%s:%d:%s", e.CustomerID, e.AmountCents, e.SKU)
		id := fmt.Sprintf("%s@%d", r.StreamID, r.Version)
		s.queue.Publish(id, body)
		if duplicateFirst && i == 0 {
			s.queue.Publish(id, body)
		}
		s.relayed = r.Position
	}
}

func inStock(v *cqrs.ProductListView, category string) []bool {
	var out []bool
	for _, r := range v.ListCategory(category) {
		out = append(out, r.InStock)
	}
	return out
}

func TestOrdersFlowThroughEveryDataPattern(t *testing.T) {
	s := newShop(t)
	for _, o := range []struct {
		id, customer string
		amount       int
		sku          string
	}{{"o1", "c1", 1200, "sku-1"}, {"o3", "c1", 4000, "sku-2"}, {"o4", "c1", 1200, "sku-404"}} {
		if err := s.place(o.id, o.customer, o.amount, o.sku); err != nil {
			t.Fatal(err)
		}
	}
	if err := s.place("o2", "c2", 4000, "sku-2"); !errors.Is(err, dps.ErrCreditLimitExceeded) {
		t.Fatalf("o2: %v", err) // refused by the customer service: no event
	}
	if s.events.Version("order-o2") != 0 {
		t.Fatal("refused order has an event")
	}
	if c, _ := s.customers.AvailableCredit("c1"); c != 3600 {
		t.Fatalf("available = %d", c)
	}
	// A retried request cannot record the same order twice: the stream moved on.
	if _, err := s.events.Append("order-o1", 0, []any{orderPlaced{"o1", "c1", 1200, "sku-1"}}); !errors.Is(err, es.ErrConcurrencyConflict) {
		t.Fatalf("duplicate append: %v", err)
	}

	s.relay(true)
	want := []dlq.Delivery{
		{MessageID: "order-o1@1", Outcome: dlq.Acked, Attempt: 1},
		{MessageID: "order-o1@1", Outcome: dlq.Acked, Attempt: 1}, // acknowledged, skipped by billing
		{MessageID: "order-o3@1", Outcome: dlq.Acked, Attempt: 1},
		{MessageID: "order-o4@1", Outcome: dlq.Retried, Attempt: 1},
		{MessageID: "order-o4@1", Outcome: dlq.DeadLettered, Attempt: 2},
	}
	if got := s.consumer.Drain(); !reflect.DeepEqual(got, want) {
		t.Fatalf("deliveries = %+v", got)
	}
	if s.billing.Value("c1") != 5200 || s.billing.Duplicates() != 1 {
		t.Fatalf("billed %d, duplicates %d", s.billing.Value("c1"), s.billing.Duplicates())
	}
	dead := s.dead.Entries()
	if len(dead) != 1 || dead[0].MessageID != "order-o4@1" || dead[0].Attempts != 2 || !strings.Contains(dead[0].Reason, "sku-404") {
		t.Fatalf("dead letters = %+v", dead)
	}

	// Eventually consistent: the old stock until the projection runs.
	if got := inStock(s.view, "living"); !reflect.DeepEqual(got, []bool{true}) || s.projector.Lag() != 2 {
		t.Fatalf("before projection: %v lag %d", got, s.projector.Lag())
	}
	s.projector.Project()
	if !reflect.DeepEqual(inStock(s.view, "living"), []bool{false}) || !reflect.DeepEqual(inStock(s.view, "kitchen"), []bool{true}) {
		t.Fatal("projection did not show the stock changes")
	}

	// Fix the cause, then redrive the dead letter.
	s.catalog.CreateProduct("sku-404", "Kettle", "kitchen", 1200)
	s.catalog.AdjustStock("sku-404", 5)
	if s.dead.Redrive(s.queue) != 1 {
		t.Fatal("redrive count")
	}
	if got := s.consumer.Drain(); len(got) != 1 || got[0].Outcome != dlq.Acked {
		t.Fatalf("after redrive = %+v", got)
	}
	if s.billing.Value("c1") != 6400 {
		t.Fatalf("billed %d", s.billing.Value("c1"))
	}
	s.projector.Project()
	if rows := s.view.ListCategory("kitchen"); len(rows) != 2 || rows[1].SKU != "sku-404" {
		t.Fatalf("kitchen = %+v", rows)
	}
}

func TestRelayingTwicePublishesNothingNew(t *testing.T) {
	s := newShop(t)
	s.place("o1", "c1", 1200, "sku-1")
	s.relay(false)
	s.relay(false)
	if s.queue.Depth() != 1 {
		t.Fatalf("depth = %d", s.queue.Depth())
	}
}

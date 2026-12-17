//go:build regression

// Regression tests: microservices data.
//
// Author: Animesh Kumar Dubey

package regression

// Fixtures databaseperservice.json, cqrs.json, eventsourcing.json,
// idempotentconsumer.json and deadletterqueue.json. Every case is an
// operation script: ops is a list of [name, args...] applied to fresh
// objects and expected[i] is the result of ops[i] ("error" = must fail,
// null = returns nothing). Results are compared after a JSON round trip, so
// Go ints and the fixtures' JSON numbers compare equal.

import (
	"encoding/json"
	"errors"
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

// dataScriptCase is one operation-script case.
type dataScriptCase struct {
	Name        string            `json:"name"`
	RetentionMS int64             `json:"retention_ms"`
	MaxAttempts int               `json:"max_attempts"`
	Ops         [][]any           `json:"ops"`
	Expected    []json.RawMessage `json:"expected"`
}

// op is one fixture operation: it gets the arguments and returns a
// JSON-able result or an error (which becomes "error").
type op func(args []any) (any, error)

func dataStr(a any) string { return a.(string) }
func dataNum(a any) int    { return int(a.(float64)) }

// runScript applies c.Ops through table and compares every result.
func runScript(t *testing.T, c dataScriptCase, table map[string]op) {
	t.Helper()
	for i, o := range c.Ops {
		fn, ok := table[o[0].(string)]
		if !ok {
			t.Fatalf("unknown op %v", o[0])
		}
		result, err := fn(o[1:])
		if err != nil {
			result = errorMarker
		}
		gotJSON, _ := json.Marshal(result)
		var got, want any
		json.Unmarshal(gotJSON, &got)
		json.Unmarshal(c.Expected[i], &want)
		if !reflect.DeepEqual(got, want) {
			t.Fatalf("op %d %v = %s, want %s", i, o, gotJSON, c.Expected[i])
		}
	}
}

func loadScripts(t *testing.T, name string) []dataScriptCase {
	var fx struct {
		Cases []dataScriptCase `json:"cases"`
	}
	loadFixture(t, name, &fx)
	return fx.Cases
}

// none adapts an operation that returns only an error ("returns nothing").
func none(err error) (any, error) { return nil, err }

func TestFixtureDatabasePerService(t *testing.T) {
	for _, c := range loadScripts(t, "databaseperservice") {
		t.Run(c.Name, func(t *testing.T) {
			customers := dps.NewCustomerService()
			orders := dps.NewOrderService(customers)
			runScript(t, c, map[string]op{
				"register_customer": func(a []any) (any, error) { return none(customers.RegisterCustomer(dataStr(a[0]), dataNum(a[1]))) },
				"place_order": func(a []any) (any, error) {
					_, err := orders.PlaceOrder(dataStr(a[0]), dataStr(a[1]), dataNum(a[2]))
					return nil, err
				},
				"cancel_order":     func(a []any) (any, error) { return none(orders.CancelOrder(dataStr(a[0]))) },
				"order_status":     func(a []any) (any, error) { return orders.OrderStatus(dataStr(a[0])) },
				"available_credit": func(a []any) (any, error) { return customers.AvailableCredit(dataStr(a[0])) },
				"reserve_credit": func(a []any) (any, error) {
					return none(customers.ReserveCredit(dataStr(a[0]), dataStr(a[1]), dataNum(a[2])))
				},
				"release_credit": func(a []any) (any, error) { return customers.ReleaseCredit(dataStr(a[0]), dataStr(a[1])) },
			})
		})
	}
}

func TestFixtureCQRS(t *testing.T) {
	type row struct {
		SKU        string `json:"sku"`
		Name       string `json:"name"`
		PriceCents int    `json:"price_cents"`
		InStock    bool   `json:"in_stock"`
	}
	for _, c := range loadScripts(t, "cqrs") {
		t.Run(c.Name, func(t *testing.T) {
			w := cqrs.NewCatalogWriteModel()
			v := cqrs.NewProductListView()
			p := cqrs.NewCatalogProjector(w, v)
			runScript(t, c, map[string]op{
				"create_product": func(a []any) (any, error) {
					return none(w.CreateProduct(dataStr(a[0]), dataStr(a[1]), dataStr(a[2]), dataNum(a[3])))
				},
				"change_price": func(a []any) (any, error) { return none(w.ChangePrice(dataStr(a[0]), dataNum(a[1]))) },
				"adjust_stock": func(a []any) (any, error) { return none(w.AdjustStock(dataStr(a[0]), dataNum(a[1]))) },
				"project":      func([]any) (any, error) { return p.Project(), nil },
				"lag":          func([]any) (any, error) { return p.Lag(), nil },
				"list_category": func(a []any) (any, error) {
					out := []row{}
					for _, r := range v.ListCategory(dataStr(a[0])) {
						out = append(out, row{r.SKU, r.Name, r.PriceCents, r.InStock})
					}
					return out, nil
				},
				"categories": func([]any) (any, error) { return v.Categories(), nil },
			})
		})
	}
}

func TestFixtureEventSourcing(t *testing.T) {
	for _, c := range loadScripts(t, "eventsourcing") {
		t.Run(c.Name, func(t *testing.T) {
			store := es.NewEventStore()
			accounts := es.NewAccountService(store)
			runScript(t, c, map[string]op{
				"open":     func(a []any) (any, error) { return accounts.OpenAccount(dataStr(a[0]), dataStr(a[1])) },
				"deposit":  func(a []any) (any, error) { return accounts.Deposit(dataStr(a[0]), dataNum(a[1])) },
				"withdraw": func(a []any) (any, error) { return accounts.Withdraw(dataStr(a[0]), dataNum(a[1])) },
				"close":    func(a []any) (any, error) { return accounts.CloseAccount(dataStr(a[0])) },
				"balance":  func(a []any) (any, error) { return accounts.Balance(dataStr(a[0])) },
				"version":  func(a []any) (any, error) { return store.Version(dataStr(a[0])), nil },
				"history":  func(a []any) (any, error) { return accounts.History(dataStr(a[0])), nil },
				// A raw append that bypasses the business rules, to show the version check.
				"append_deposit": func(a []any) (any, error) {
					return store.Append(dataStr(a[0]), dataNum(a[1]), []any{es.MoneyDeposited{AmountCents: dataNum(a[2])}})
				},
			})
		})
	}
}

func TestFixtureIdempotentConsumer(t *testing.T) {
	for _, c := range loadScripts(t, "idempotentconsumer") {
		t.Run(c.Name, func(t *testing.T) {
			var now int64
			failNext := false
			consumer, err := ic.New(func(m ic.Message, tx *ic.ConsumerTransaction) error {
				account, amountText, _ := strings.Cut(m.Body, ":")
				amount, _ := strconv.Atoi(amountText)
				if amount <= 0 {
					return errors.New("amount must be positive")
				}
				tx.Put(account, tx.Get(account)+amount)
				if failNext { // fails after writing: a missing rollback would leak the write
					failNext = false
					return errors.New("handler failed")
				}
				return nil
			}, func() int64 { return now }, c.RetentionMS)
			if err != nil {
				t.Fatal(err)
			}
			runScript(t, c, map[string]op{
				"handle": func(a []any) (any, error) {
					return consumer.Handle(ic.Message{MessageID: dataStr(a[0]), Body: dataStr(a[1])})
				},
				"fail_next":  func([]any) (any, error) { failNext = true; return nil, nil },
				"balance":    func(a []any) (any, error) { return consumer.Value(dataStr(a[0])), nil },
				"advance":    func(a []any) (any, error) { now += int64(dataNum(a[0])); return nil, nil },
				"remembered": func([]any) (any, error) { return consumer.Remembered(), nil },
				"duplicates": func([]any) (any, error) { return consumer.Duplicates(), nil },
			})
		})
	}
}

func TestFixtureDeadLetterQueue(t *testing.T) {
	var fx struct {
		InvalidMaxAttempts []int            `json:"invalid_max_attempts"`
		Cases              []dataScriptCase `json:"cases"`
	}
	loadFixture(t, "deadletterqueue", &fx)
	for _, n := range fx.InvalidMaxAttempts {
		if _, err := dlq.NewRetryingConsumer(dlq.NewWorkQueue(), dlq.NewDeadLetterQueue(), nil, n); err == nil {
			t.Errorf("max attempts %d accepted", n)
		}
	}
	type delivery struct {
		ID      string `json:"id"`
		Outcome string `json:"outcome"`
		Attempt int    `json:"attempt"`
	}
	type deadLetter struct {
		ID       string `json:"id"`
		Body     string `json:"body"`
		Reason   string `json:"reason"`
		Attempts int    `json:"attempts"`
	}
	toJSON := func(d dlq.Delivery) delivery { return delivery{d.MessageID, string(d.Outcome), d.Attempt} }
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			queue, dead := dlq.NewWorkQueue(), dlq.NewDeadLetterQueue()
			fixed := false
			consumer, err := dlq.NewRetryingConsumer(queue, dead, func(m dlq.QueueMessage) error {
				if strings.HasPrefix(m.Body, "poison") && !fixed {
					return errors.New("cannot process " + m.Body)
				}
				if n, ok := strings.CutPrefix(m.Body, "flaky:"); ok {
					if limit, _ := strconv.Atoi(n); m.Attempts <= limit {
						return errors.New("temporary failure")
					}
				}
				return nil
			}, c.MaxAttempts)
			if err != nil {
				t.Fatal(err)
			}
			runScript(t, c, map[string]op{
				"publish": func(a []any) (any, error) { queue.Publish(dataStr(a[0]), dataStr(a[1])); return nil, nil },
				"process": func([]any) (any, error) {
					if d, ok := consumer.ProcessNext(); ok {
						return toJSON(d), nil
					}
					return nil, nil
				},
				"drain": func([]any) (any, error) {
					out := []delivery{}
					for _, d := range consumer.Drain() {
						out = append(out, toJSON(d))
					}
					return out, nil
				},
				"dead_letters": func([]any) (any, error) {
					out := []deadLetter{}
					for _, d := range dead.Entries() {
						out = append(out, deadLetter{d.MessageID, d.Body, d.Reason, d.Attempts})
					}
					return out, nil
				},
				"deploy_fix": func([]any) (any, error) { fixed = true; return nil, nil },
				"redrive":    func([]any) (any, error) { return dead.Redrive(queue), nil },
				"depth":      func([]any) (any, error) { return queue.Depth(), nil },
				"processed":  func([]any) (any, error) { return consumer.Acked(), nil },
			})
		})
	}
}

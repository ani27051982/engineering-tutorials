//go:build regression

// Regression tests: communication.
//
// Author: Animesh Kumar Dubey

package regression

// Fixture replays for the microservices communication lessons
// (servicediscovery, apicomposition, backendforfrontend, pubsub). Each result
// is marshalled to JSON and compared with the fixture's expected value, so
// the snake_case field names in the fixtures are checked as well.

import (
	"encoding/json"
	"errors"
	"fmt"
	"reflect"
	"testing"
	"time"

	"tutorials/designpatterns/microservices/apicomposition"
	bff "tutorials/designpatterns/microservices/backendforfrontend"
	"tutorials/designpatterns/microservices/pubsub"
	"tutorials/designpatterns/microservices/servicediscovery"
)

// sameJSON compares a Go value with a fixture value after a JSON round trip,
// so numbers, nil slices and field names are judged the way the fixture
// encodes them.
func sameJSON(t *testing.T, got any, want json.RawMessage) bool {
	t.Helper()
	data, err := json.Marshal(got)
	if err != nil {
		t.Fatal(err)
	}
	var g, w any
	if err := json.Unmarshal(data, &g); err != nil {
		t.Fatal(err)
	}
	if err := json.Unmarshal(want, &w); err != nil {
		t.Fatal(err)
	}
	return reflect.DeepEqual(g, w)
}

// orError maps an error to the fixture's "error" marker.
func orError(v any, err error) any {
	if err != nil {
		return errorMarker
	}
	return v
}

// opScript is the shape shared by the servicediscovery and pubsub fixtures.
type opScript struct {
	Name     string            `json:"name"`
	TTLMS    int64             `json:"ttl_ms"`
	VTMS     int64             `json:"visibility_timeout_ms"`
	Ops      [][]any           `json:"ops"`
	Expected []json.RawMessage `json:"expected"`
}

func str(op []any, i int) string { return op[i].(string) }

func num(op []any, i int) int { return int(op[i].(float64)) }

func TestFixtureServiceDiscovery(t *testing.T) {
	var fx struct {
		Cases []opScript `json:"cases"`
	}
	loadFixture(t, "servicediscovery", &fx)
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			clock := &msClock{t: time.UnixMilli(0)}
			reg, err := servicediscovery.NewRegistry(time.Duration(c.TTLMS)*time.Millisecond, clock.Now)
			if err != nil {
				t.Fatal(err)
			}
			client := servicediscovery.NewClient(reg)
			for i, op := range c.Ops {
				var got any
				switch str(op, 0) {
				case "advance":
					clock.t = clock.t.Add(time.Duration(num(op, 1)) * time.Millisecond)
				case "register":
					got = orError(nil, reg.Register(str(op, 1), str(op, 2), str(op, 3)))
				case "heartbeat":
					got = orError(nil, reg.Heartbeat(str(op, 1), str(op, 2)))
				case "deregister":
					got = reg.Deregister(str(op, 1), str(op, 2))
				case "evict_expired":
					got = reg.EvictExpired()
				case "healthy_instances":
					instances, err := reg.HealthyInstances(str(op, 1))
					ids := []string{}
					for _, in := range instances {
						ids = append(ids, in.InstanceID)
					}
					got = orError(ids, err)
				case "next_instance":
					in, err := client.NextInstance(str(op, 1))
					got = orError(in.Address, err)
				default:
					t.Fatalf("unknown op %v", op)
				}
				if !sameJSON(t, got, c.Expected[i]) {
					t.Errorf("op %d %v = %v, want %s", i, op, got, c.Expected[i])
				}
			}
		})
	}
}

// fixtureDownstream implements the three downstream services from the
// fixture's data; a service listed in failing, or a missing record, fails.
type fixtureDownstream struct {
	Users map[string]struct {
		Name string `json:"name"`
	} `json:"users"`
	Orders map[string]struct {
		UserID string  `json:"user_id"`
		Items  [][]any `json:"items"`
	} `json:"orders"`
	Recommendations map[string][]string `json:"recommendations"`
	failing         map[string]bool
}

func (d *fixtureDownstream) GetUser(id string) (apicomposition.User, error) {
	u, ok := d.Users[id]
	if d.failing["users"] || !ok {
		return apicomposition.User{}, fmt.Errorf("users: %s unavailable", id)
	}
	return apicomposition.User{ID: id, Name: u.Name}, nil
}

func (d *fixtureDownstream) GetOrder(id string) (apicomposition.Order, error) {
	o, ok := d.Orders[id]
	if d.failing["orders"] || !ok {
		return apicomposition.Order{}, fmt.Errorf("orders: %s unavailable", id)
	}
	order := apicomposition.Order{ID: id, UserID: o.UserID}
	for _, it := range o.Items {
		order.Items = append(order.Items, apicomposition.OrderLine{
			SKU: it[0].(string), Quantity: int(it[1].(float64)), UnitPriceCents: int64(it[2].(float64)),
		})
	}
	return order, nil
}

func (d *fixtureDownstream) Recommend(userID string) ([]string, error) {
	r, ok := d.Recommendations[userID]
	if d.failing["recommendations"] || !ok {
		return nil, fmt.Errorf("recommendations: %s unavailable", userID)
	}
	return r, nil
}

func TestFixtureAPIComposition(t *testing.T) {
	var fx struct {
		Downstream fixtureDownstream `json:"downstream"`
		Cases      []struct {
			Name     string          `json:"name"`
			UserID   string          `json:"user_id"`
			OrderID  string          `json:"order_id"`
			Failing  []string        `json:"failing"`
			Expected json.RawMessage `json:"expected"`
		} `json:"cases"`
	}
	loadFixture(t, "apicomposition", &fx)
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			d := fx.Downstream
			d.failing = map[string]bool{}
			for _, f := range c.Failing {
				d.failing[f] = true
			}
			composer := apicomposition.NewOrderDetailsComposer(&d, &d, &d)
			details, err := composer.GetOrderDetails(c.UserID, c.OrderID)
			var got any = errorMarker
			if err == nil {
				got = map[string]any{
					"order_id": details.OrderID, "user_name": details.UserName,
					"total_cents": details.TotalCents, "item_count": details.ItemCount,
					"recommendations": details.Recommendations, "errors": details.Errors,
				}
			} else {
				var ce *apicomposition.CompositionError
				if !errors.As(err, &ce) {
					t.Fatalf("error is %T, want *CompositionError", err)
				}
			}
			if !sameJSON(t, got, c.Expected) {
				t.Errorf("got %v, want %s", got, c.Expected)
			}
		})
	}
}

func TestFixtureBackendForFrontend(t *testing.T) {
	var fx struct {
		Products       []bff.Product `json:"products"`
		MobilePageSize int           `json:"mobile_page_size"`
		WebPageSize    int           `json:"web_page_size"`
		RelatedLimit   int           `json:"related_limit"`
		Cases          []struct {
			Name     string `json:"name"`
			Requests []struct {
				Client   string          `json:"client"`
				Op       string          `json:"op"`
				Arg      any             `json:"arg"`
				Expected json.RawMessage `json:"expected"`
			} `json:"requests"`
		} `json:"cases"`
	}
	loadFixture(t, "backendforfrontend", &fx)
	catalog := bff.NewCatalog(fx.Products)
	mobile, err := bff.NewMobileBFF(catalog, fx.MobilePageSize)
	if err != nil {
		t.Fatal(err)
	}
	web, err := bff.NewWebBFF(catalog, fx.WebPageSize, fx.RelatedLimit)
	if err != nil {
		t.Fatal(err)
	}
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			for _, r := range c.Requests {
				var got any
				switch r.Client + "/" + r.Op {
				case "mobile/product_list":
					got = orError(mobile.ProductList(int(r.Arg.(float64))))
				case "mobile/product_detail":
					got = orError(mobile.ProductDetail(r.Arg.(string)))
				case "web/product_list":
					got = orError(web.ProductList(int(r.Arg.(float64))))
				case "web/product_detail":
					got = orError(web.ProductDetail(r.Arg.(string)))
				default:
					t.Fatalf("unknown request %s/%s", r.Client, r.Op)
				}
				if !sameJSON(t, got, r.Expected) {
					t.Errorf("%s %s(%v) = %+v, want %s", r.Client, r.Op, r.Arg, got, r.Expected)
				}
			}
		})
	}
}

func TestFixturePubSub(t *testing.T) {
	var fx struct {
		Cases []opScript `json:"cases"`
	}
	loadFixture(t, "pubsub", &fx)
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			clock := &msClock{t: time.UnixMilli(0)}
			b, err := pubsub.NewBroker(time.Duration(c.VTMS)*time.Millisecond, clock.Now)
			if err != nil {
				t.Fatal(err)
			}
			for i, op := range c.Ops {
				var got any
				switch str(op, 0) {
				case "advance":
					clock.t = clock.t.Add(time.Duration(num(op, 1)) * time.Millisecond)
				case "subscribe":
					got = orError(nil, b.Subscribe(str(op, 1), str(op, 2)))
				case "unsubscribe":
					got = b.Unsubscribe(str(op, 1))
				case "publish":
					got = orError(b.Publish(str(op, 1), str(op, 2)))
				case "poll":
					msgs, err := b.Poll(str(op, 1), num(op, 2))
					if msgs == nil {
						msgs = []pubsub.Message{} // an empty poll is [] in the fixture
					}
					got = orError(msgs, err)
				case "ack":
					got = orError(b.Ack(str(op, 1), str(op, 2)))
				case "pending_count":
					got = orError(b.PendingCount(str(op, 1)))
				default:
					t.Fatalf("unknown op %v", op)
				}
				if !sameJSON(t, got, c.Expected[i]) {
					t.Errorf("op %d %v = %v, want %s", i, op, got, c.Expected[i])
				}
			}
		})
	}
}

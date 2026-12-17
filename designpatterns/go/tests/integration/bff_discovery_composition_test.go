//go:build integration

// Integration tests: bff discovery composition.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"tutorials/designpatterns/microservices/apicomposition"
	"tutorials/designpatterns/microservices/apigateway"
	bff "tutorials/designpatterns/microservices/backendforfrontend"
	"tutorials/designpatterns/microservices/pubsub"
	"tutorials/designpatterns/microservices/servicediscovery"
)

// commClock is a settable fake clock shared by the registry and the broker.
type commClock struct{ t time.Time }

func (c *commClock) Now() time.Time { return c.t }

func (c *commClock) set(ms int64) { c.t = time.UnixMilli(ms) }

// mobileStack is gateway -> mobile BFF -> service discovery + API composition
// -> pub/sub. The BFF answers GET /mobile/orders/{id} for the user in
// X-User-Id: every downstream call first asks the DiscoveryClient for an
// instance (round robin), the OrderDetailsComposer joins the three answers,
// and "order.viewed" is published for an analytics subscription on order.*.
type mobileStack struct {
	clock     *commClock
	registry  *servicediscovery.Registry
	discovery *servicediscovery.Client
	broker    *pubsub.Broker
	gateway   *apigateway.Gateway
	calls     map[string]int // address -> calls received; stands in for the network
}

// downstream implements the three downstream service interfaces; each
// call goes through discovery first, like a client-side load-balanced proxy.
type downstream struct{ s *mobileStack }

func (d downstream) hit(service string) error {
	in, err := d.s.discovery.NextInstance(service)
	if err != nil {
		return err // unknown service or no healthy instance: the call fails
	}
	d.s.calls[in.Address]++
	return nil
}

func (d downstream) GetUser(id string) (apicomposition.User, error) {
	if err := d.hit("users"); err != nil {
		return apicomposition.User{}, err
	}
	return apicomposition.User{ID: id, Name: map[string]string{"u-1": "Ada"}[id]}, nil
}

func (d downstream) GetOrder(id string) (apicomposition.Order, error) {
	if err := d.hit("orders"); err != nil {
		return apicomposition.Order{}, err
	}
	if id != "o-1" {
		return apicomposition.Order{}, fmt.Errorf("no order %s", id)
	}
	return apicomposition.Order{ID: "o-1", UserID: "u-1", Items: []apicomposition.OrderLine{
		{SKU: "book", Quantity: 2, UnitPriceCents: 1500}, {SKU: "pen", Quantity: 1, UnitPriceCents: 250},
	}}, nil
}

func (d downstream) Recommend(string) ([]string, error) {
	if err := d.hit("recommendations"); err != nil {
		return nil, err
	}
	return []string{"lamp", "desk"}, nil
}

func newMobileStack(t *testing.T) *mobileStack {
	t.Helper()
	s := &mobileStack{clock: &commClock{t: time.UnixMilli(0)}, calls: map[string]int{}}
	var err error
	if s.registry, err = servicediscovery.NewRegistry(10*time.Second, s.clock.Now); err != nil {
		t.Fatal(err)
	}
	s.discovery = servicediscovery.NewClient(s.registry)
	if s.broker, err = pubsub.NewBroker(5*time.Second, s.clock.Now); err != nil {
		t.Fatal(err)
	}
	for _, r := range [][3]string{
		{"users", "users-a", "10.0.1.1:80"}, {"users", "users-b", "10.0.1.2:80"},
		{"orders", "orders-a", "10.0.2.1:80"}, {"recommendations", "recs-a", "10.0.3.1:80"},
	} {
		if err := s.registry.Register(r[0], r[1], r[2]); err != nil {
			t.Fatal(err)
		}
	}
	if err := s.broker.Subscribe("analytics", "order.*"); err != nil {
		t.Fatal(err)
	}
	ds := downstream{s}
	composer := apicomposition.NewOrderDetailsComposer(ds, ds, ds)
	mobile, err := bff.NewMobileBFF(bff.NewCatalog([]bff.Product{
		{ID: "p1", Name: "Trail Shoe", Description: "Light", PriceCents: 8999, ImageURL: "https://img/p1.jpg", Category: "shoes", Stock: 3, WeightGrams: 640},
	}), 2)
	if err != nil {
		t.Fatal(err)
	}

	router := apigateway.NewRouter()
	if err := router.Add("/mobile", "mobile-bff"); err != nil {
		t.Fatal(err)
	}
	s.gateway = apigateway.NewGateway(router, nil)
	s.gateway.Register("mobile-bff", apigateway.HandlerFunc(func(r apigateway.Request) (apigateway.Response, error) {
		parts := strings.Split(strings.TrimPrefix(r.Path, "/"), "/") // mobile, orders, <id>
		if len(parts) == 2 && parts[1] == "products" {
			page, err := mobile.ProductList(1)
			if err != nil {
				return apigateway.Response{}, err
			}
			var b strings.Builder
			for _, c := range page.Items {
				b.WriteString(c.ID + ":" + c.ThumbnailURL)
			}
			return apigateway.Response{Status: http.StatusOK, Body: b.String()}, nil
		}
		userID := r.Headers["X-User-Id"] // the gateway canonicalises header names
		d, err := composer.GetOrderDetails(userID, parts[2])
		var ce *apicomposition.CompositionError
		if errors.As(err, &ce) {
			// A required downstream failed: the BFF answers 502 itself.
			return apigateway.Response{Status: http.StatusBadGateway, Body: "cannot build order details: " + ce.Part}, nil
		}
		if err != nil {
			return apigateway.Response{}, err
		}
		if _, err := s.broker.Publish("order.viewed", d.OrderID+":"+userID); err != nil {
			return apigateway.Response{}, err
		}
		recs := "-"
		if d.Recommendations != nil {
			recs = strings.Join(d.Recommendations, ",")
		}
		return apigateway.Response{Status: http.StatusOK, Body: fmt.Sprintf(
			"order=%s user=%s total_cents=%d items=%d recommendations=%s errors=%s",
			d.OrderID, d.UserName, d.TotalCents, d.ItemCount, recs, strings.Join(d.Errors, ","))}, nil
	}))
	return s
}

func (s *mobileStack) get(path string) apigateway.Response {
	return s.gateway.Handle(apigateway.Request{Method: http.MethodGet, Path: path, Headers: map[string]string{"X-User-Id": "u-1"}})
}

const fullOrderBody = "order=o-1 user=Ada total_cents=3250 items=3 recommendations=lamp,desk errors="

func TestComposedOrderDetailsThroughTheGateway(t *testing.T) {
	s := newMobileStack(t)
	resp := s.get("/mobile/orders/o-1")
	if resp.Status != http.StatusOK || resp.Body != fullOrderBody {
		t.Fatalf("%d %q", resp.Status, resp.Body)
	}
	if resp.Headers[apigateway.RequestIDHeader] != "req-1" {
		t.Fatalf("request id: %v", resp.Headers)
	}
}

func TestDiscoverySpreadsUserCallsOverBothInstances(t *testing.T) {
	s := newMobileStack(t)
	s.get("/mobile/orders/o-1")
	s.get("/mobile/orders/o-1")
	if s.calls["10.0.1.1:80"] != 1 || s.calls["10.0.1.2:80"] != 1 || s.calls["10.0.2.1:80"] != 2 {
		t.Fatalf("calls %v", s.calls)
	}
}

func TestOrderViewedEventReachesAnalyticsOnceAcknowledged(t *testing.T) {
	s := newMobileStack(t)
	s.get("/mobile/orders/o-1")
	msgs, err := s.broker.Poll("analytics", 10)
	if err != nil || len(msgs) != 1 || msgs[0].Topic != "order.viewed" || msgs[0].Payload != "o-1:u-1" {
		t.Fatalf("%+v %v", msgs, err)
	}
	if ok, _ := s.broker.Ack("analytics", msgs[0].ID); !ok {
		t.Fatal("ack failed")
	}
	if n, _ := s.broker.PendingCount("analytics"); n != 0 {
		t.Fatalf("pending %d", n)
	}
}

func TestExpiredRecommendationsInstanceGivesAPartialResponse(t *testing.T) {
	s := newMobileStack(t)
	s.clock.set(6_000)
	for _, r := range [][2]string{{"users", "users-a"}, {"users", "users-b"}, {"orders", "orders-a"}} {
		if err := s.registry.Heartbeat(r[0], r[1]); err != nil {
			t.Fatal(err)
		}
	}
	s.clock.set(10_000) // recs-a missed its heartbeat and expired
	resp := s.get("/mobile/orders/o-1")
	if resp.Status != http.StatusOK || !strings.HasSuffix(resp.Body, "recommendations=- errors=recommendations") {
		t.Fatalf("%d %q", resp.Status, resp.Body)
	}
}

func TestMissingOrderIsABadGatewayAndPublishesNothing(t *testing.T) {
	s := newMobileStack(t)
	resp := s.get("/mobile/orders/o-404")
	if resp.Status != http.StatusBadGateway || resp.Body != "cannot build order details: order" {
		t.Fatalf("%d %q", resp.Status, resp.Body)
	}
	if n, _ := s.broker.PendingCount("analytics"); n != 0 {
		t.Fatalf("pending %d", n)
	}
}

func TestMobileProductListIsServedByTheSameBFF(t *testing.T) {
	s := newMobileStack(t)
	if body := s.get("/mobile/products").Body; body != "p1:https://img/p1.jpg?w=200" {
		t.Fatalf("%q", body)
	}
}

// TestOneComposedRequestOverRealHTTP puts the gateway behind a real
// listener on 127.0.0.1 with an ephemeral port (httptest) and sends one
// composed request through net/http.
func TestOneComposedRequestOverRealHTTP(t *testing.T) {
	s := newMobileStack(t)
	front := httptest.NewServer(s.gateway)
	defer front.Close()
	if !strings.HasPrefix(front.URL, "http://127.0.0.1:") {
		t.Fatalf("not on loopback: %s", front.URL)
	}
	req, _ := http.NewRequest(http.MethodGet, front.URL+"/mobile/orders/o-1", nil)
	req.Header.Set("X-User-Id", "u-1")
	// No proxy: a proxy setting must never intercept calls to our own loopback server.
	client := &http.Client{Transport: &http.Transport{Proxy: nil}, Timeout: 5 * time.Second}
	resp, err := client.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	body, _ := io.ReadAll(resp.Body)
	if resp.StatusCode != http.StatusOK || string(body) != fullOrderBody {
		t.Fatalf("%d %q", resp.StatusCode, body)
	}
	if resp.Header.Get(apigateway.RequestIDHeader) != "req-1" {
		t.Fatalf("request id: %v", resp.Header)
	}
	msgs, _ := s.broker.Poll("analytics", 10)
	if len(msgs) != 1 || msgs[0].Payload != "o-1:u-1" {
		t.Fatalf("%+v", msgs)
	}
}

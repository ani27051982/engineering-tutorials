// Command demo runs the Correlation ID lesson and prints each step.
//
// A middleware on each service reads X-Correlation-ID from the incoming
// request (or creates one), puts it on every log line the handler writes,
// forwards it on every downstream call, and returns it in the response. So
// grepping one id finds the whole request across services. An invalid
// incoming id is replaced, and the replacement is logged as a warning. Time
// is fixed and ids are sequential, so the output never changes.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/correlationid/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	cid "tutorials/designpatterns/microservices/correlationid"
)

func main() {
	fmt.Println("== Correlation ID ==")
	clock := func() int64 { return 1000 }
	sink := func(service, line string) { fmt.Printf("  log %-8s %s\n", service, line) }

	payments := cid.NewCorrelationMiddleware("payments", cid.SequentialIDs("pay-"), clock, sink, cid.LogJSON).
		Wrap(func(req cid.Request, ctx *cid.RequestContext) cid.Response {
			_ = ctx.Log("INFO", "payment captured", map[string]string{"amount_cents": "2500"})
			return cid.Response{Status: 200, Body: "paid"}
		})
	gateway := cid.NewCorrelationMiddleware("gateway", cid.SequentialIDs("gw-"), clock, sink, cid.LogKV).
		Wrap(func(req cid.Request, ctx *cid.RequestContext) cid.Response {
			_ = ctx.Log("INFO", "request received", map[string]string{"path": req.Path})
			// Call forwards the id: the downstream never generates its own.
			return ctx.Call(payments, cid.Request{Method: "POST", Path: "/payments"})
		})

	send := func(label string, headers map[string]string) {
		fmt.Printf("%s:\n", label)
		resp := gateway(cid.Request{Method: "GET", Path: "/checkout", Headers: headers})
		id, _ := resp.Header(cid.CorrelationHeader)
		fmt.Printf("  response %d %q, %s: %s\n", resp.Status, resp.Body, cid.CorrelationHeader, id)
	}
	send("request without an id", nil)
	// Header names are case-insensitive; a valid incoming id is kept.
	send("request with x-correlation-id: mobile-abc.1", map[string]string{"x-correlation-id": "mobile-abc.1"})
	// Error path: an id with spaces or too long is replaced, not trusted.
	send("request with an invalid id", map[string]string{cid.CorrelationHeader: "bad id; DROP TABLE"})

	fmt.Printf("IsValidCorrelationID(\"a-b_c.9\") -> %v; (65 chars) -> %v\n",
		cid.IsValidCorrelationID("a-b_c.9"), cid.IsValidCorrelationID(fmt.Sprintf("%065d", 0)))

	// A handler that logs at an unknown level gets an error back.
	h := cid.NewCorrelationMiddleware("audit", cid.SequentialIDs("au-"), clock, sink, "").
		Wrap(func(req cid.Request, ctx *cid.RequestContext) cid.Response {
			if err := ctx.Log("LOUD", "hello", nil); err != nil {
				fmt.Printf("  ctx.Log(LOUD) -> error: %v\n", err)
			}
			return cid.Response{Status: 204}
		})
	fmt.Println("audit request:")
	h(cid.Request{Method: "GET", Path: "/"})
}

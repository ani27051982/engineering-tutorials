// Command demo runs the Log Aggregation lesson and prints each step.
//
// Two services log in different formats (orders writes JSON, payments
// writes key=value). The aggregator parses both into one LogRecord shape,
// drops lines it cannot parse (and counts them), and answers queries by
// service, minimum level, time range and fields, so one order can be followed
// across services. Time is a manual millisecond clock.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/logaggregation/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	la "tutorials/designpatterns/microservices/logaggregation"
)

func main() {
	fmt.Println("== Log aggregation ==")
	now := int64(1000)
	clock := func() int64 { return now }
	logs := la.NewAggregator()
	sink := func(service, line string) {
		ok := logs.Ingest(service, line)
		fmt.Printf("  %-8s %-5v %s\n", service, ok, line)
	}
	orders, _ := la.NewServiceLogger("orders", la.FormatJSON, clock, sink)
	payments, _ := la.NewServiceLogger("payments", la.FormatKV, clock, sink)

	fmt.Println("ingest (service, accepted, raw line):")
	orders.Log(la.LevelInfo, "order created", map[string]string{"order_id": "42", "items": "3"})
	now = 1010
	payments.Log(la.LevelWarn, "retrying card", map[string]string{"order_id": "42"})
	now = 1020
	payments.Log(la.LevelError, "card declined", map[string]string{"order_id": "42", "reason": "insufficient funds"})
	now = 1030
	orders.Log(la.LevelInfo, "order created", map[string]string{"order_id": "43"})
	sink("payments", "panic: runtime error") // not a structured line
	fmt.Printf("Records() -> %d, DroppedCount() -> %d\n", len(logs.Records()), logs.DroppedCount())

	show := func(label string, q la.LogQuery) {
		hits, err := logs.Query(q)
		if err != nil {
			fmt.Printf("%s -> error: %v\n", label, err)
			return
		}
		fmt.Printf("%s -> %d hit(s)\n", label, len(hits))
		for _, r := range hits {
			fmt.Printf("    %d %s %s %q %v\n", r.TimestampMs, r.Service, r.Level, r.Message, r.Fields)
		}
	}
	// One query follows order 42 through both services, whatever their format.
	show("Query(order_id=42)", la.LogQuery{Fields: map[string]string{"order_id": "42"}})
	show("Query(min WARN)", la.LogQuery{MinLevel: "warn"})
	// Edge case: the time range is half-open, [from, to): 1030 is excluded.
	show("Query(orders, 1000 <= ts < 1030)", la.LogQuery{Service: "orders", FromTs: la.Ms(1000), ToTs: la.Ms(1030)})

	counts, _ := logs.CountByLevel(la.LogQuery{})
	fmt.Printf("CountByLevel() -> %v\n", counts)

	show("Query(min LEVEL=FATAL)", la.LogQuery{MinLevel: "FATAL"})
	show("Query(from 2000 to 1000)", la.LogQuery{FromTs: la.Ms(2000), ToTs: la.Ms(1000)})
	if _, err := la.NewServiceLogger("x", "xml", clock, sink); err != nil {
		fmt.Printf("NewServiceLogger(xml) -> error: %v\n", err)
	}
}

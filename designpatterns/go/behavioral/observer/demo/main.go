// Command demo runs the Observer lesson and prints each step.
//
// Subscribers register on topics of an in-process EventBus; Publish notifies
// them in subscription order and returns how many it reached. The demo shows
// a duplicate subscription being refused, a topic nobody listens to,
// unsubscribing, and a subscriber that subscribes another one while being
// notified (the bus delivers to a snapshot, so this neither deadlocks nor
// changes the current delivery).
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./behavioral/observer/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/designpatterns/behavioral/observer"
)

func main() {
	fmt.Println("== Observer ==")
	bus := observer.NewEventBus()
	logger := func(name string) observer.Subscriber {
		return observer.NewSubscriber(name, func(topic, msg string) {
			fmt.Printf("    %s got %s: %s\n", name, topic, msg)
		})
	}

	fmt.Printf("Subscribe(email, order.paid) -> %v\n", bus.Subscribe(logger("email"), "order.paid"))
	fmt.Printf("Subscribe(audit, order.paid) -> %v\n", bus.Subscribe(logger("audit"), "order.paid"))
	// Names are unique per topic, so a second "email" is refused.
	fmt.Printf("Subscribe(email again) -> %v\n", bus.Subscribe(logger("email"), "order.paid"))

	fmt.Println("Publish(order.paid, #42):")
	fmt.Printf("  reached %d subscribers\n", bus.Publish("order.paid", "#42"))

	// Edge case: publishing to an empty topic is fine and reaches nobody.
	fmt.Printf("Publish(order.refunded) -> reached %d\n", bus.Publish("order.refunded", "#42"))

	// A subscriber that changes the bus while it is being notified: the
	// publish works on a copy of the list, so the newcomer only sees the next
	// event.
	late := logger("late")
	bus.Subscribe(observer.NewSubscriber("recruiter", func(topic, _ string) {
		bus.Subscribe(late, topic)
	}), "order.paid")
	fmt.Println("Publish(order.paid, #43) with a subscriber that adds 'late':")
	fmt.Printf("  reached %d (email, audit, recruiter; late joins after this publish)\n", bus.Publish("order.paid", "#43"))
	fmt.Println("Publish(order.paid, #44):")
	fmt.Printf("  reached %d (late included now)\n", bus.Publish("order.paid", "#44"))

	fmt.Printf("Unsubscribe(audit) -> %v, count now %d\n", bus.Unsubscribe("audit", "order.paid"), bus.SubscriberCount("order.paid"))
	// Error path: the bus reports "not found" with false instead of an error.
	fmt.Printf("Unsubscribe(nobody) -> %v\n", bus.Unsubscribe("nobody", "order.paid"))
}

// Command demo runs the Factory Method lesson and prints each step.
//
// It asks the default Factory for every channel, sends one message through
// each Notifier, registers a new channel without touching any caller (the
// open/closed principle), and shows the three error paths: an unknown
// channel, a blank recipient and an SMS that is too long.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./creational/factorymethod/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"
	"strings"

	"tutorials/designpatterns/creational/factorymethod"
)

// slackNotifier is a channel the lesson does not know about. It only has to
// satisfy factorymethod.Notifier to plug into the factory.
type slackNotifier struct{}

func (slackNotifier) Channel() string { return "slack" }

func (slackNotifier) Send(to, message string) (string, error) {
	return fmt.Sprintf("slack to #%s: %s", to, message), nil
}

func main() {
	fmt.Println("== Factory method ==")
	f := factorymethod.NewFactory()
	fmt.Printf("Channels() -> %v\n", f.Channels())

	// The caller only ever sees the Notifier interface, never EmailNotifier etc.
	for _, ch := range []string{"email", "sms", "push"} {
		n, err := f.Create(ch)
		if err != nil {
			fmt.Printf("Create(%s) -> error: %v\n", ch, err)
			continue
		}
		receipt, _ := n.Send("ada@example.com", "Your order shipped")
		fmt.Printf("Create(%s).Send -> %q\n", ch, receipt)
	}

	// Adding a channel is one Register call; no existing code changes.
	f.Register("slack", func() factorymethod.Notifier { return slackNotifier{} })
	n, _ := f.Create("slack")
	receipt, _ := n.Send("ops", "deploy finished")
	fmt.Printf("Register(slack); Create(slack).Send -> %q; Channels() -> %v\n", receipt, f.Channels())

	// Error paths: errors are values wrapped with %w, so errors.Is works on them.
	if _, err := f.Create("fax"); err != nil {
		fmt.Printf("Create(fax) -> error: %v\n", err)
	}
	email, _ := f.Create("email")
	if _, err := email.Send("  ", "hi"); err != nil {
		fmt.Printf("email.Send(blank recipient) -> error: %v\n", err)
	}
	sms, _ := f.Create("sms")
	long := strings.Repeat("x", factorymethod.MaxSMSLength+1)
	if _, err := sms.Send("+15550100", long); err != nil {
		fmt.Printf("sms.Send(%d chars) -> error: %v\n", len(long), err)
	}
}

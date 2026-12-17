// Unit tests for factorymethod.go in the factorymethod package.
//
// Author: Animesh Kumar Dubey

package factorymethod_test

import (
	"errors"
	"strings"
	"testing"

	"tutorials/designpatterns/creational/factorymethod"
)

func TestCreateEachChannel(t *testing.T) {
	f := factorymethod.NewFactory()
	cases := []struct{ channel, to, want string }{
		{"email", "ada@example.com", "email to ada@example.com: hello"},
		{"sms", "+15550100", "sms to +15550100: hello"},
		{"push", "device-42", "push to device-42: hello"},
	}
	for _, c := range cases {
		t.Run(c.channel, func(t *testing.T) {
			n, err := f.Create(c.channel)
			if err != nil {
				t.Fatal(err)
			}
			if n.Channel() != c.channel {
				t.Fatalf("Channel() = %q", n.Channel())
			}
			got, err := n.Send(c.to, "hello")
			if err != nil || got != c.want {
				t.Fatalf("Send = %q, %v; want %q", got, err, c.want)
			}
		})
	}
}

func TestUnknownChannel(t *testing.T) {
	_, err := factorymethod.NewFactory().Create("pigeon")
	if !errors.Is(err, factorymethod.ErrUnknownChannel) {
		t.Fatalf("err = %v, want ErrUnknownChannel", err)
	}
	// Matching is exact on purpose.
	if _, err := factorymethod.NewFactory().Create("Email"); !errors.Is(err, factorymethod.ErrUnknownChannel) {
		t.Fatalf("Email should be unknown, err = %v", err)
	}
}

func TestEmptyRecipient(t *testing.T) {
	for _, ch := range []string{"email", "sms", "push"} {
		n, _ := factorymethod.NewFactory().Create(ch)
		if _, err := n.Send("  ", "x"); !errors.Is(err, factorymethod.ErrEmptyRecipient) {
			t.Fatalf("%s: err = %v", ch, err)
		}
	}
}

func TestSMSLengthLimitCountsRunes(t *testing.T) {
	n, _ := factorymethod.NewFactory().Create("sms")
	ok := strings.Repeat("é", factorymethod.MaxSMSLength) // 320 bytes, 160 runes
	if _, err := n.Send("+1", ok); err != nil {
		t.Fatalf("160 runes rejected: %v", err)
	}
	if _, err := n.Send("+1", ok+"!"); !errors.Is(err, factorymethod.ErrMessageTooLong) {
		t.Fatalf("161 runes: err = %v", err)
	}
}

// slackNotifier proves the factory is open for extension without edits.
type slackNotifier struct{}

func (slackNotifier) Channel() string { return "slack" }
func (slackNotifier) Send(to, msg string) (string, error) {
	return "slack to " + to + ": " + msg, nil
}

func TestRegisterNewChannel(t *testing.T) {
	f := factorymethod.NewFactory()
	f.Register("slack", func() factorymethod.Notifier { return slackNotifier{} })
	n, err := f.Create("slack")
	if err != nil {
		t.Fatal(err)
	}
	if got, _ := n.Send("#ops", "deployed"); got != "slack to #ops: deployed" {
		t.Fatalf("got %q", got)
	}
	want := "email,push,slack,sms"
	if got := strings.Join(f.Channels(), ","); got != want {
		t.Fatalf("Channels = %s, want %s", got, want)
	}
	if len(factorymethod.NewEmptyFactory().Channels()) != 0 {
		t.Fatal("empty factory has channels")
	}
}

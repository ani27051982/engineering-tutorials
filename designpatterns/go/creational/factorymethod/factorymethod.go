// Package factorymethod shows the Factory Method pattern: callers ask a
// Factory for a Notifier by channel name ("email", "sms", "push") and get back
// an interface value, never a concrete type. Adding a channel means
// registering one more constructor; no caller changes (open/closed principle).
//
// Author: Animesh Kumar Dubey
package factorymethod

import (
	"errors"
	"fmt"
	"sort"
	"strings"
)

// Sentinel errors. Compare with errors.Is, never by message.
var (
	// ErrUnknownChannel is returned by Create for a channel nobody registered.
	ErrUnknownChannel = errors.New("factorymethod: unknown channel")
	// ErrEmptyRecipient is returned by Send when the recipient is blank.
	ErrEmptyRecipient = errors.New("factorymethod: empty recipient")
	// ErrMessageTooLong is returned by the SMS notifier for over-long text.
	ErrMessageTooLong = errors.New("factorymethod: message too long")
)

// MaxSMSLength is the single-segment SMS limit in characters.
const MaxSMSLength = 160

// Notifier is the product interface every channel implements.
type Notifier interface {
	// Channel returns the name this notifier was registered under.
	Channel() string
	// Send delivers message to the recipient and returns a human-readable
	// receipt such as "email to a@b.c: hi".
	Send(to, message string) (string, error)
}

// Creator builds a fresh Notifier. A factory stores one Creator per channel.
type Creator func() Notifier

// Factory maps channel names to Creators. The zero value is not usable; use
// NewFactory (pre-loaded with email, sms and push) or NewEmptyFactory.
type Factory struct {
	creators map[string]Creator
}

// NewEmptyFactory returns a factory with no channels registered.
func NewEmptyFactory() *Factory {
	return &Factory{creators: make(map[string]Creator)}
}

// NewFactory returns a factory that knows the three built-in channels.
func NewFactory() *Factory {
	f := NewEmptyFactory()
	f.Register("email", func() Notifier { return EmailNotifier{} })
	f.Register("sms", func() Notifier { return SMSNotifier{} })
	f.Register("push", func() Notifier { return PushNotifier{} })
	return f
}

// Register adds or replaces the Creator for channel.
func (f *Factory) Register(channel string, create Creator) {
	f.creators[channel] = create
}

// Create returns a new Notifier for channel, or ErrUnknownChannel.
// Channel names are matched exactly: "Email" is not "email". Being strict
// keeps configuration mistakes visible instead of silently "fixing" them.
func (f *Factory) Create(channel string) (Notifier, error) {
	create, ok := f.creators[channel]
	if !ok {
		return nil, fmt.Errorf("%w: %q", ErrUnknownChannel, channel)
	}
	return create(), nil
}

// Channels lists the registered channel names in ascending order.
func (f *Factory) Channels() []string {
	names := make([]string, 0, len(f.creators))
	for name := range f.creators {
		names = append(names, name)
	}
	sort.Strings(names)
	return names
}

// checkRecipient is shared validation, so every product rejects blanks the
// same way.
func checkRecipient(to string) error {
	if strings.TrimSpace(to) == "" {
		return ErrEmptyRecipient
	}
	return nil
}

// EmailNotifier sends e-mail. (In this tutorial "sending" formats a receipt.)
type EmailNotifier struct{}

// Channel returns "email".
func (EmailNotifier) Channel() string { return "email" }

// Send returns "email to <to>: <message>".
func (EmailNotifier) Send(to, message string) (string, error) {
	if err := checkRecipient(to); err != nil {
		return "", err
	}
	return fmt.Sprintf("email to %s: %s", to, message), nil
}

// SMSNotifier sends text messages, limited to MaxSMSLength characters.
type SMSNotifier struct{}

// Channel returns "sms".
func (SMSNotifier) Channel() string { return "sms" }

// Send returns "sms to <to>: <message>" or ErrMessageTooLong.
// Length is counted in runes, not bytes, so "é" counts as one character.
func (SMSNotifier) Send(to, message string) (string, error) {
	if err := checkRecipient(to); err != nil {
		return "", err
	}
	if n := len([]rune(message)); n > MaxSMSLength {
		return "", fmt.Errorf("%w: %d > %d", ErrMessageTooLong, n, MaxSMSLength)
	}
	return fmt.Sprintf("sms to %s: %s", to, message), nil
}

// PushNotifier sends mobile push notifications to a device id.
type PushNotifier struct{}

// Channel returns "push".
func (PushNotifier) Channel() string { return "push" }

// Send returns "push to <to>: <message>".
func (PushNotifier) Send(to, message string) (string, error) {
	if err := checkRecipient(to); err != nil {
		return "", err
	}
	return fmt.Sprintf("push to %s: %s", to, message), nil
}

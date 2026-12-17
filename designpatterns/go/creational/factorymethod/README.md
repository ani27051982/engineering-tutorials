# Factory Method (Go)

**What it is.** Object creation goes through a factory that returns an
interface (`Notifier`), so callers never name a concrete type. The factory
picks the implementation from data: here a channel name, `"email"`, `"sms"` or
`"push"`.

**When to use it.** When the concrete type is chosen at run time (from
configuration, user input, a message) or when you want to add implementations
without editing the code that uses them.

## Trade-offs

* Pro: callers depend only on the interface; new channels are one `Register`
  call (open/closed principle).
* Pro: shared validation (empty recipient) lives in one place.
* Con: an extra indirection; for one or two fixed types a plain constructor
  (`NewEmail()`) is simpler and more idiomatic Go.
* Go note: there are no classes to subclass, so the "factory method" is a map
  of constructor functions (`Creator`). That is the idiomatic Go form.

## API

```go
type Notifier interface {
    Channel() string
    Send(to, message string) (string, error)
}
func NewFactory() *Factory                          // email, sms, push
func NewEmptyFactory() *Factory
func (f *Factory) Register(channel string, c Creator)
func (f *Factory) Create(channel string) (Notifier, error) // ErrUnknownChannel
func (f *Factory) Channels() []string
var ErrUnknownChannel, ErrEmptyRecipient, ErrMessageTooLong error
```

`Send` returns `"<channel> to <to>: <message>"`. SMS rejects messages over 160
characters (counted in runes, not bytes).

## Usage

```go
n, err := factorymethod.NewFactory().Create("email")
if err != nil { return err }
receipt, err := n.Send("ada@example.com", "Your order shipped")
// receipt == "email to ada@example.com: Your order shipped"
```

## Common mistakes

* A big `switch channel` in every caller instead of one factory.
* Returning concrete types from the factory: callers start type-asserting and
  the decoupling is gone.
* Silently falling back to a default channel on a typo. Return an error.
* Counting SMS length with `len(s)` (bytes) instead of runes.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./creational/factorymethod/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.

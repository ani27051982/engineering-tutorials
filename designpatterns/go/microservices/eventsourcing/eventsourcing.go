// Package eventsourcing shows the Event Sourcing pattern with a bank account.
//
// An account is never saved as {balance: 3800}. Only its events are saved,
// in an append-only EventStore with one stream per account: AccountOpened,
// MoneyDeposited, MoneyWithdrawn, AccountClosed. The balance is whatever
// replaying those events gives (Replay).
//
// Every append says which stream version the writer based its decision on.
// If someone else appended in the meantime the versions differ and the
// append fails with a *ConcurrencyConflictError: optimistic concurrency
// without locks. The loser reloads, decides again and retries.
//
// This is the compact pattern lesson; system-design/event-sourcing-cqrs in
// this repository goes further (snapshots, projections, schema changes).
//
// Author: Animesh Kumar Dubey
package eventsourcing

import (
	"errors"
	"fmt"
	"reflect"
	"sync"
)

// Sentinel errors. Every business-rule error wraps ErrAccount, so
// errors.Is(err, ErrAccount) matches all of them.
var (
	ErrConcurrencyConflict = errors.New("eventsourcing: concurrency conflict")
	ErrEmptyAppend         = errors.New("eventsourcing: nothing to append")
	ErrAccount             = errors.New("eventsourcing: account rule broken")
	ErrUnknownAccount      = fmt.Errorf("%w: unknown account", ErrAccount)
	ErrAccountClosed       = fmt.Errorf("%w: account is closed", ErrAccount)
	ErrAccountExists       = fmt.Errorf("%w: account already exists", ErrAccount)
	ErrInvalidAmount       = fmt.Errorf("%w: amount must be positive", ErrAccount)
	ErrInsufficientFunds   = fmt.Errorf("%w: insufficient funds", ErrAccount)
	ErrNonZeroBalance      = fmt.Errorf("%w: withdraw the balance before closing", ErrAccount)
)

// ConcurrencyConflictError reports an append whose expected version did not
// match the stream's current version. errors.Is(err, ErrConcurrencyConflict)
// is true for it.
type ConcurrencyConflictError struct {
	StreamID string
	Expected int
	Actual   int
}

// Error implements error.
func (e *ConcurrencyConflictError) Error() string {
	return fmt.Sprintf("stream %s: expected version %d, actual %d", e.StreamID, e.Expected, e.Actual)
}

// Is makes errors.Is(err, ErrConcurrencyConflict) work.
func (e *ConcurrencyConflictError) Is(target error) bool { return target == ErrConcurrencyConflict }

// AccountOpened: the account exists from now on.
type AccountOpened struct{ Owner string }

// MoneyDeposited: money came in.
type MoneyDeposited struct{ AmountCents int }

// MoneyWithdrawn: money went out.
type MoneyWithdrawn struct{ AmountCents int }

// AccountClosed: no more commands are accepted.
type AccountClosed struct{}

// RecordedEvent is an event as stored: its stream, its 1-based version in
// that stream and its 1-based position across all streams.
type RecordedEvent struct {
	StreamID string
	Version  int
	Position int
	Event    any
}

// Type returns the event's type name, e.g. "MoneyDeposited".
func (r RecordedEvent) Type() string {
	t := reflect.TypeOf(r.Event)
	for t.Kind() == reflect.Pointer {
		t = t.Elem()
	}
	return t.Name()
}

// EventStore is append-only storage for event streams with per-stream
// versions. It is safe for concurrent use: the version check and the write
// happen under one lock, which is what makes the optimistic check sound.
type EventStore struct {
	mu      sync.Mutex
	streams map[string][]RecordedEvent
	all     []RecordedEvent // every event in append order (global positions)
}

// NewEventStore returns a store with no streams.
func NewEventStore() *EventStore {
	return &EventStore{streams: make(map[string][]RecordedEvent)}
}

// Version is the number of events in the stream; 0 if it does not exist.
func (s *EventStore) Version(streamID string) int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return len(s.streams[streamID])
}

// Append appends events if the stream is still at expectedVersion and
// returns the new version. All events are written or none. It fails with
// ErrEmptyAppend or a *ConcurrencyConflictError.
func (s *EventStore) Append(streamID string, expectedVersion int, events []any) (int, error) {
	if len(events) == 0 {
		return 0, ErrEmptyAppend
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	stream := s.streams[streamID]
	if actual := len(stream); actual != expectedVersion {
		return 0, &ConcurrencyConflictError{StreamID: streamID, Expected: expectedVersion, Actual: actual}
	}
	for _, e := range events {
		recorded := RecordedEvent{StreamID: streamID, Version: len(stream) + 1, Position: len(s.all) + 1, Event: e}
		stream = append(stream, recorded)
		s.all = append(s.all, recorded)
	}
	s.streams[streamID] = stream
	return len(stream), nil
}

// ReadStream returns the stream's events, oldest first (empty for an
// unknown stream).
func (s *EventStore) ReadStream(streamID string) []RecordedEvent {
	s.mu.Lock()
	defer s.mu.Unlock()
	return append([]RecordedEvent{}, s.streams[streamID]...)
}

// ReadAll returns the events of every stream with a global position greater
// than afterPosition: what a projection or a relay subscribes to.
func (s *EventStore) ReadAll(afterPosition int) []RecordedEvent {
	s.mu.Lock()
	defer s.mu.Unlock()
	afterPosition = max(afterPosition, 0)
	if afterPosition >= len(s.all) {
		return []RecordedEvent{}
	}
	return append([]RecordedEvent{}, s.all[afterPosition:]...)
}

// BankAccount is the current state of an account, derived from its events.
// It is never stored.
type BankAccount struct {
	AccountID    string
	Owner        string
	BalanceCents int
	IsOpen       bool
	Version      int // 0 means the account does not exist
}

// Replay rebuilds the state by applying recorded in order. Applying never
// validates: a stored event already happened.
func Replay(accountID string, recorded []RecordedEvent) BankAccount {
	a := BankAccount{AccountID: accountID}
	for _, r := range recorded {
		switch e := r.Event.(type) {
		case AccountOpened:
			a.Owner, a.BalanceCents, a.IsOpen = e.Owner, 0, true
		case MoneyDeposited:
			a.BalanceCents += e.AmountCents
		case MoneyWithdrawn:
			a.BalanceCents -= e.AmountCents
		case AccountClosed:
			a.IsOpen = false
		}
		a.Version = r.Version
	}
	return a
}

// The decisions below check the rules against the current state and return
// the events that should happen. They change nothing; the service appends.

// Deposit returns the events of a deposit, or ErrUnknownAccount,
// ErrAccountClosed or ErrInvalidAmount.
func (a BankAccount) Deposit(amountCents int) ([]any, error) {
	if err := a.requireOpen(); err != nil {
		return nil, err
	}
	if amountCents <= 0 {
		return nil, ErrInvalidAmount
	}
	return []any{MoneyDeposited{amountCents}}, nil
}

// Withdraw returns the events of a withdrawal. Withdrawing the whole balance
// is allowed; more fails with ErrInsufficientFunds (no overdraft).
func (a BankAccount) Withdraw(amountCents int) ([]any, error) {
	if err := a.requireOpen(); err != nil {
		return nil, err
	}
	if amountCents <= 0 {
		return nil, ErrInvalidAmount
	}
	if amountCents > a.BalanceCents {
		return nil, fmt.Errorf("%w: balance %d, requested %d", ErrInsufficientFunds, a.BalanceCents, amountCents)
	}
	return []any{MoneyWithdrawn{amountCents}}, nil
}

// Close returns the events of closing the account; the balance must be zero.
func (a BankAccount) Close() ([]any, error) {
	if err := a.requireOpen(); err != nil {
		return nil, err
	}
	if a.BalanceCents != 0 {
		return nil, ErrNonZeroBalance
	}
	return []any{AccountClosed{}}, nil
}

func (a BankAccount) requireOpen() error {
	if a.Version == 0 {
		return fmt.Errorf("%w: %s", ErrUnknownAccount, a.AccountID)
	}
	if !a.IsOpen {
		return fmt.Errorf("%w: %s", ErrAccountClosed, a.AccountID)
	}
	return nil
}

// AccountService is the application service: load, decide, append.
type AccountService struct {
	store *EventStore
}

// NewAccountService keeps accounts in store, one stream per account id.
func NewAccountService(store *EventStore) *AccountService {
	return &AccountService{store: store}
}

// Load replays the account's stream (an unknown account has Version 0).
func (s *AccountService) Load(accountID string) BankAccount {
	return Replay(accountID, s.store.ReadStream(accountID))
}

// OpenAccount starts a new stream and returns its version (1). It fails with
// ErrAccountExists if the stream already has events (open or closed).
func (s *AccountService) OpenAccount(accountID, owner string) (int, error) {
	if s.store.Version(accountID) != 0 {
		return 0, fmt.Errorf("%w: %s", ErrAccountExists, accountID)
	}
	return s.store.Append(accountID, 0, []any{AccountOpened{owner}})
}

// Deposit deposits and returns the new version.
func (s *AccountService) Deposit(accountID string, amountCents int) (int, error) {
	return s.decide(accountID, func(a BankAccount) ([]any, error) { return a.Deposit(amountCents) })
}

// Withdraw withdraws and returns the new version.
func (s *AccountService) Withdraw(accountID string, amountCents int) (int, error) {
	return s.decide(accountID, func(a BankAccount) ([]any, error) { return a.Withdraw(amountCents) })
}

// CloseAccount closes the account and returns the new version.
func (s *AccountService) CloseAccount(accountID string) (int, error) {
	return s.decide(accountID, BankAccount.Close)
}

func (s *AccountService) decide(accountID string, decision func(BankAccount) ([]any, error)) (int, error) {
	a := s.Load(accountID)
	events, err := decision(a)
	if err != nil {
		return 0, err
	}
	// Append with the version we decided on: if another writer got in
	// first, the state we checked may be stale, so the append must fail.
	return s.store.Append(accountID, a.Version, events)
}

// Balance returns the balance after replaying every event, or
// ErrUnknownAccount.
func (s *AccountService) Balance(accountID string) (int, error) {
	a := s.Load(accountID)
	if a.Version == 0 {
		return 0, fmt.Errorf("%w: %s", ErrUnknownAccount, accountID)
	}
	return a.BalanceCents, nil
}

// History returns the event type names of the stream, oldest first (empty
// if unknown).
func (s *AccountService) History(accountID string) []string {
	out := []string{}
	for _, r := range s.store.ReadStream(accountID) {
		out = append(out, r.Type())
	}
	return out
}

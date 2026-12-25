// Errors. Every way a call can fail has a reason and an HTTP status. The
// reason travels in the body of the answer, and the caller turns it back
// into the same error, so errors.Is works across a hop.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"context"
	"errors"
	"net/http"
)

// Error is a failure with a fixed reason and HTTP status. Wrap it with
// fmt.Errorf("%w: ...") to add details.
type Error struct {
	Status int
	Reason string
	Text   string
}

// Error returns the text.
func (e *Error) Error() string { return e.Text }

// reasons finds an Error by its reason.
var reasons = map[string]*Error{}

func failure(status int, reason, text string) *Error {
	e := &Error{status, reason, text}
	reasons[reason] = e
	return e
}

// What a client may see.
var (
	ErrBadRequest  = failure(http.StatusBadRequest, "bad_request", "bad request")
	ErrLogin       = failure(http.StatusUnauthorized, "login", "a valid login token is needed")
	ErrNoCustomer  = failure(http.StatusNotFound, "unknown_customer", "this customer has not been placed in a cell")
	ErrNotFound    = failure(http.StatusNotFound, "not_found", "there is nothing at this address")
	ErrTooLarge    = failure(http.StatusRequestEntityTooLarge, "too_large", "the request body is too large")
	ErrKeyReused   = failure(http.StatusUnprocessableEntity, "key_reused", "this idempotency key was used for a different order")
	ErrRateLimited = failure(http.StatusTooManyRequests, "rate_limited", "this customer sends too many requests")
	ErrInternal    = failure(http.StatusInternalServerError, "internal", "internal error")
	ErrBroken      = failure(http.StatusBadGateway, "broken", "the server stopped while it worked on this request; send it again with the same key")
	ErrCellDown    = failure(http.StatusServiceUnavailable, "cell_unavailable", "the part of the service that holds your data does not answer")
	ErrNoMap       = failure(http.StatusServiceUnavailable, "no_map", "the router does not know the cells yet")
	ErrPaused      = failure(http.StatusServiceUnavailable, "paused", "your data is being moved; try again in a moment")
	ErrDeadline    = failure(http.StatusGatewayTimeout, "deadline", "the request ran out of time; send it again with the same key")
)

// What a cell tells a router. Neither reaches a client.
var (
	// ErrMoved means: not here any more, or not at the epoch of the call.
	ErrMoved = failure(http.StatusMisdirectedRequest, "moved", "this customer is not in this cell at that epoch")
	// ErrUnsigned refuses a call that no router or control plane has signed.
	ErrUnsigned = failure(http.StatusUnauthorized, "unsigned", "only signed calls are accepted")
)

// What the control plane sees.
var (
	// ErrStaleMover refuses a mover that somebody else has replaced.
	ErrStaleMover = failure(http.StatusConflict, "stale_mover", "a newer mover has taken over")
	// ErrSwitched refuses to undo a move whose map change has happened.
	ErrSwitched = failure(http.StatusConflict, "switched", "the map has changed already, the move can only go forward")
	// ErrState refuses a step that does not fit the state of the customer.
	ErrState = failure(http.StatusConflict, "wrong_state", "that does not fit the state of this customer")
	// ErrLogGone means that the commit log no longer reaches back that far.
	ErrLogGone = failure(http.StatusGone, "log_gone", "the commit log no longer reaches back that far")
	// ErrFull means that no cell has room.
	ErrFull = failure(http.StatusConflict, "full", "no cell has room for this customer")
	// ErrTooBig means that the customer would not fit into an empty cell.
	ErrTooBig = failure(http.StatusUnprocessableEntity, "too_big", "this customer is bigger than a whole cell")
)

// ReasonOf returns the Error inside err. An ended context is ErrDeadline and
// anything unknown an internal error.
func ReasonOf(err error) *Error {
	var e *Error
	switch {
	case errors.As(err, &e):
		return e
	case errors.Is(err, context.DeadlineExceeded), errors.Is(err, context.Canceled):
		return ErrDeadline
	default:
		return ErrInternal
	}
}

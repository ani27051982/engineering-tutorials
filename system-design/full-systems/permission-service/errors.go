// Errors. Every way a request can fail has a reason (for metrics, logs and
// callers) and an HTTP status. There is no error that means "allowed", and
// no code path turns one into it.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"context"
	"errors"
	"net/http"
)

// Error is a failure with a fixed reason and HTTP status. Wrap it with
// fmt.Errorf("%w: ...") to add details; ReasonOf still finds it.
type Error struct {
	Status int
	Reason string
	Text   string
}

// Error returns the text.
func (e *Error) Error() string { return e.Text }

// The failures of the service. The 503 group means "no answer now": the
// caller must treat it as a no and may try again.
var (
	ErrBadRequest  = &Error{http.StatusBadRequest, "bad_request", "bad request"}
	ErrBadToken    = &Error{http.StatusBadRequest, "bad_token", "the freshness token was not issued by this service"}
	ErrFutureToken = &Error{http.StatusBadRequest, "future_token", "the version is newer than the newest commit"}
	ErrLogin       = &Error{http.StatusUnauthorized, "login", "a valid login token is needed"}
	ErrUnsigned    = &Error{http.StatusUnauthorized, "unsigned", "only calls signed by the gateway are accepted"}
	ErrForbidden   = &Error{http.StatusForbidden, "forbidden", "this app may not do that"}
	ErrConflict    = &Error{http.StatusConflict, "precondition_failed", "a precondition does not hold"}
	ErrLogGone     = &Error{http.StatusGone, "log_gone", "the change log no longer reaches back that far"}
	ErrTooLarge    = &Error{http.StatusRequestEntityTooLarge, "too_large", "the request body is too large"}
	ErrTooDeep     = &Error{http.StatusUnprocessableEntity, "too_deep", "the check follows more nested rules than allowed"}
	ErrTooWide     = &Error{http.StatusUnprocessableEntity, "too_wide", "the check visits more groups and objects than allowed"}
	ErrRateLimited = &Error{http.StatusTooManyRequests, "rate_limited", "this app sends too many requests"}

	ErrStoreDown   = &Error{http.StatusServiceUnavailable, "store_unavailable", "the permission store does not answer"}
	ErrStoreSlow   = &Error{http.StatusServiceUnavailable, "store_timeout", "the permission store did not answer in time"}
	ErrBreakerOpen = &Error{http.StatusServiceUnavailable, "breaker_open", "the permission store failed a moment ago, not asking it now"}
	ErrMainCut     = &Error{http.StatusServiceUnavailable, "main_unreachable", "the main region cannot be reached from here"}
	ErrVersionGone = &Error{http.StatusServiceUnavailable, "version_gone", "the version has been cleaned up"}
	ErrTooStale    = &Error{http.StatusServiceUnavailable, "too_stale", "the newest permissions known here are too old"}
	ErrDeadline    = &Error{http.StatusServiceUnavailable, "deadline", "the request ran out of time"}
	ErrNoServer    = &Error{http.StatusServiceUnavailable, "no_server", "the server behind the gateway does not answer"}

	// errBehind never reaches a client: the gateway sends the check on to the
	// main region when a region answers with it, because it does not have the version yet or its
	// replicas fail.
	errBehind = &Error{http.StatusMisdirectedRequest, "behind", "this region cannot answer it"}

	errInternal = &Error{http.StatusInternalServerError, "internal", "internal error"}
)

// Classify returns the Error inside err. An ended context counts as
// ErrDeadline, and anything unknown as an internal error.
func Classify(err error) *Error {
	var e *Error
	switch {
	case errors.As(err, &e):
		return e
	case errors.Is(err, context.DeadlineExceeded), errors.Is(err, context.Canceled):
		return ErrDeadline
	default:
		return errInternal
	}
}

// Unavailable reports whether err means "the service cannot know right now",
// the only case in which an older cached answer may be used instead.
func Unavailable(err error) bool { return Classify(err).Status == http.StatusServiceUnavailable }

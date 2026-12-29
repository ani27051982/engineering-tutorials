// Requests as the shedder sees them: a priority class, a tenant, an
// estimated cost, a shard and the client's propagated deadline, plus the
// reasons a request can be shed.
//
// Author: Animesh Kumar Dubey

package shedding

import (
	"fmt"
	"time"
)

// Class is a request's priority. A lower value is more important and is
// shed last.
type Class int

// The four classes, most important first.
const (
	Critical   Class = iota // checkout: revenue, shed last
	Normal                  // browse and search: what users wait for
	Background              // prefetch: nobody is waiting yet
	Retry                   // a retried attempt of a normal or background request
	numClasses
)

// Classes lists every class, most important first.
var Classes = []Class{Critical, Normal, Background, Retry}

func (c Class) String() string {
	switch c {
	case Critical:
		return "critical"
	case Normal:
		return "normal"
	case Background:
		return "background"
	case Retry:
		return "retry"
	}
	return fmt.Sprintf("class(%d)", int(c))
}

// ParseClass reads the name String returns.
func ParseClass(s string) (Class, bool) {
	for _, c := range Classes {
		if c.String() == s {
			return c, true
		}
	}
	return 0, false
}

// ClassForAttempt is the class of attempt number attempt (1 = first try)
// of a request whose own class is base. Retries of normal and background
// requests are demoted to Retry, so they are shed first; a retried
// checkout stays Critical because it carries an idempotency key and is
// the request the business cares about most.
func ClassForAttempt(base Class, attempt int) Class {
	if attempt > 1 && base != Critical {
		return Retry
	}
	return base
}

// Reason says why a request was shed.
type Reason string

// Shedding reasons, as they appear in X-Shed-Reason and in metrics.
const (
	ReasonConcurrency  Reason = "concurrency_limit" // every worker busy and the queue full
	ReasonDeadline     Reason = "deadline"          // the client's deadline has passed or cannot be met
	ReasonQueueTimeout Reason = "queue_timeout"     // CoDel: waited longer than the queue allows now
	ReasonClassBudget  Reason = "class_budget"      // the class has used its share of capacity
	ReasonEvicted      Reason = "evicted"           // pushed out of a full queue by a more important request
	ReasonTenant       Reason = "tenant_share"      // the tenant holds more than its fair share
	ReasonExpensive    Reason = "expensive"         // a costly request while the server is busy
	ReasonCancelled    Reason = "cancelled"         // the client went away while queued
)

// AllReasons lists every reason in a stable order.
var AllReasons = []Reason{ReasonConcurrency, ReasonDeadline, ReasonQueueTimeout, ReasonClassBudget,
	ReasonEvicted, ReasonTenant, ReasonExpensive, ReasonCancelled}

// Request is one attempt as the shedder sees it.
type Request struct {
	ID       string
	Class    Class
	Tenant   string
	Cost     float64   // estimated work, in cost units (1 = a cheap read)
	Shard    int       // used by Sharded
	Arrival  time.Time // set by Arrive when zero
	Deadline time.Time // the client's deadline; zero when none was propagated
	Meta     any       // free for the caller (the simulation keeps its attempt here)

	enqueued time.Time
	held     bool // counted in the tenant table
	queued   bool
	startBy  time.Time // the last moment it can start and still meet its deadline
	heapPos  int       // place in the Core's deadline heap plus one (0: not in it)
}

// Enqueued is when the request entered the queue (zero if it never waited).
func (r *Request) Enqueued() time.Time { return r.enqueued }

// Drop is a request shed after it was queued (or evicted).
type Drop struct {
	Req    *Request
	Reason Reason
}

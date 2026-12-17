// Unit tests for correlationid.go in the correlationid package.
//
// Author: Animesh Kumar Dubey

package correlationid_test

import (
	"errors"
	"reflect"
	"strings"
	"testing"

	cid "tutorials/designpatterns/microservices/correlationid"
)

type recorder struct{ lines []string }

func (r *recorder) sink(service, line string) { r.lines = append(r.lines, service+"|"+line) }

func clock() int64 { return 1000 }

func ok(cid.Request, *cid.RequestContext) cid.Response { return cid.Response{Status: 200} }

func TestIsValidCorrelationID(t *testing.T) {
	cases := map[string]bool{
		"abc": true, "req_1.a-B": true, strings.Repeat("a", 64): true, strings.Repeat("a", 65): false,
		"": false, "has space": false, "a;b": false, "abc\r\nX: y": false, "café": false,
	}
	for value, want := range cases {
		if got := cid.IsValidCorrelationID(value); got != want {
			t.Errorf("IsValidCorrelationID(%q) = %v", value, got)
		}
	}
}

func TestSequentialIDs(t *testing.T) {
	next := cid.SequentialIDs("gw-")
	if a, b := next(), next(); a != "gw-1" || b != "gw-2" {
		t.Fatalf("ids = %q, %q", a, b)
	}
}

func TestMissingHeaderGetsAGeneratedIDEchoedInTheResponse(t *testing.T) {
	rec := &recorder{}
	h := cid.NewCorrelationMiddleware("gw", cid.SequentialIDs("gw-"), clock, rec.sink, cid.LogKV).Wrap(ok)
	resp := h(cid.Request{Method: "GET", Path: "/"})
	if got, _ := resp.Header(cid.CorrelationHeader); got != "gw-1" {
		t.Fatalf("response id = %q", got)
	}
	if len(rec.lines) != 0 {
		t.Fatalf("a missing header must not log a warning: %v", rec.lines)
	}
}

func TestValidHeaderIsReusedCaseInsensitively(t *testing.T) {
	h := cid.NewCorrelationMiddleware("gw", cid.SequentialIDs("gw-"), clock, (&recorder{}).sink, "").Wrap(
		func(req cid.Request, ctx *cid.RequestContext) cid.Response {
			return cid.Response{Status: 200, Headers: map[string]string{"x-correlation-id": "handler-set"}}
		})
	resp := h(cid.Request{Headers: map[string]string{"x-CORRELATION-id": "abc-123"}})
	if len(resp.Headers) != 1 || resp.Headers[cid.CorrelationHeader] != "abc-123" {
		t.Fatalf("response headers = %v (one copy, the context's id)", resp.Headers)
	}
}

func TestInvalidHeaderIsReplacedAndAWarningLogged(t *testing.T) {
	rec := &recorder{}
	h := cid.NewCorrelationMiddleware("gw", cid.SequentialIDs("gw-"), clock, rec.sink, cid.LogKV).Wrap(ok)
	for _, bad := range []string{"", "has space", strings.Repeat("x", 65), "evil\r\nX-Admin: true"} {
		rec.lines = nil
		resp := h(cid.Request{Headers: map[string]string{cid.CorrelationHeader: bad}})
		got, _ := resp.Header(cid.CorrelationHeader)
		if !strings.HasPrefix(got, "gw-") {
			t.Errorf("%q was not replaced: %q", bad, got)
		}
		want := []string{"gw|ts=1000 level=WARN msg=\"invalid correlation id replaced\" correlation_id=" + got}
		if !reflect.DeepEqual(rec.lines, want) {
			t.Errorf("logs = %q", rec.lines)
		}
	}
}

func TestHandlerSeesTheIDInItsRequestHeaders(t *testing.T) {
	var seen map[string]string
	h := cid.NewCorrelationMiddleware("gw", cid.SequentialIDs("gw-"), clock, (&recorder{}).sink, cid.LogKV).Wrap(
		func(req cid.Request, ctx *cid.RequestContext) cid.Response {
			seen = req.Headers
			if ctx.CorrelationID() != "abc" || ctx.Service() != "gw" {
				t.Errorf("ctx = %q %q", ctx.CorrelationID(), ctx.Service())
			}
			return cid.Response{Status: 200}
		})
	h(cid.Request{Headers: map[string]string{"X-CORRELATION-ID": "abc", "Accept": "*/*"}})
	if want := map[string]string{cid.CorrelationHeader: "abc", "Accept": "*/*"}; !reflect.DeepEqual(seen, want) {
		t.Fatalf("handler headers = %v", seen)
	}
}

func TestDownstreamCallCarriesTheSameID(t *testing.T) {
	rec := &recorder{}
	pay := cid.NewCorrelationMiddleware("payments", cid.SequentialIDs("pay-"), clock, rec.sink, cid.LogKV).Wrap(
		func(req cid.Request, ctx *cid.RequestContext) cid.Response {
			_ = ctx.Log("INFO", "paid", nil)
			return cid.Response{Status: 200}
		})
	orders := cid.NewCorrelationMiddleware("orders", cid.SequentialIDs("ord-"), clock, rec.sink, cid.LogJSON).Wrap(
		func(req cid.Request, ctx *cid.RequestContext) cid.Response {
			out := ctx.Outgoing(cid.Request{Headers: map[string]string{"x-correlation-id": "stale"}})
			if len(out.Headers) != 1 || out.Headers[cid.CorrelationHeader] != ctx.CorrelationID() {
				t.Errorf("outgoing headers = %v", out.Headers)
			}
			return ctx.Call(pay, cid.Request{Method: "POST", Path: "/pay"})
		})
	orders(cid.Request{})
	if want := []string{"payments|ts=1000 level=INFO msg=paid correlation_id=ord-1"}; !reflect.DeepEqual(rec.lines, want) {
		t.Fatalf("logs = %q", rec.lines)
	}
}

func TestLogOverridesACorrelationIDFieldAndRejectsUnknownLevels(t *testing.T) {
	rec := &recorder{}
	h := cid.NewCorrelationMiddleware("gw", cid.SequentialIDs("gw-"), clock, rec.sink, cid.LogJSON).Wrap(
		func(req cid.Request, ctx *cid.RequestContext) cid.Response {
			if err := ctx.Log("info", "hi", map[string]string{"correlation_id": "forged", "b": "2"}); err != nil {
				t.Error(err)
			}
			if err := ctx.Log("TRACE", "nope", nil); !errors.Is(err, cid.ErrUnknownLevel) {
				t.Errorf("err = %v", err)
			}
			return cid.Response{Status: 204}
		})
	h(cid.Request{})
	want := []string{`gw|{"ts":1000,"level":"INFO","msg":"hi","b":"2","correlation_id":"gw-1"}`}
	if !reflect.DeepEqual(rec.lines, want) {
		t.Fatalf("logs = %q", rec.lines)
	}
}

func TestUnknownLogFormatPanics(t *testing.T) {
	defer func() {
		if recover() == nil {
			t.Fatal("no panic for an unknown log format")
		}
	}()
	cid.NewCorrelationMiddleware("gw", cid.SequentialIDs("gw-"), clock, (&recorder{}).sink, "xml")
}

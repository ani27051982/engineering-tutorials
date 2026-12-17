// Unit tests for logaggregation.go in the logaggregation package.
//
// Author: Animesh Kumar Dubey

package logaggregation_test

import (
	"errors"
	"reflect"
	"testing"

	la "tutorials/designpatterns/microservices/logaggregation"
)

func mustParse(t *testing.T, service, line string) la.LogRecord {
	t.Helper()
	r, ok := la.ParseLine(service, line)
	if !ok {
		t.Fatalf("ParseLine(%q) dropped the line", line)
	}
	return r
}

func TestJSONLineBecomesARecordWithStringFields(t *testing.T) {
	r := mustParse(t, "orders", `{"ts":1000,"level":"info","msg":"order created","order_id":42,"vip":true,"user":"ada"}`)
	want := la.LogRecord{TimestampMs: 1000, Service: "orders", Level: la.LevelInfo, Message: "order created",
		Fields: map[string]string{"order_id": "42", "vip": "true", "user": "ada"}}
	if !reflect.DeepEqual(r, want) {
		t.Fatalf("record = %+v", r)
	}
}

func TestKeyValueLineBecomesTheSameShape(t *testing.T) {
	r := mustParse(t, "payments", `ts=1000 level=INFO msg="order created" order_id=42`)
	want := la.LogRecord{TimestampMs: 1000, Service: "payments", Level: la.LevelInfo, Message: "order created",
		Fields: map[string]string{"order_id": "42"}}
	if !reflect.DeepEqual(r, want) {
		t.Fatalf("record = %+v", r)
	}
}

func TestKeyValueQuotingAndEscapes(t *testing.T) {
	r := mustParse(t, "p", `ts=1  level=WARN   msg="say \"hi\"\nC:\\tmp" empty="" bare= url=/a?b=c`)
	if r.Message != "say \"hi\"\nC:\\tmp" {
		t.Fatalf("message = %q", r.Message)
	}
	if want := map[string]string{"empty": "", "bare": "", "url": "/a?b=c"}; !reflect.DeepEqual(r.Fields, want) {
		t.Fatalf("fields = %v", r.Fields)
	}
	dup := mustParse(t, "p", "ts=1 level=INFO msg=x k=1 k=2")
	if dup.Fields["k"] != "2" {
		t.Fatalf("a duplicated key must keep its last value, got %q", dup.Fields["k"])
	}
}

func TestUnparseableLinesAreRejected(t *testing.T) {
	for _, line := range []string{
		"", "   ", "garbage", "ts=1 level=INFO", "ts=1 level=warning msg=x", "ts=-1 level=INFO msg=x",
		"ts=1 level=INFO msg=x oops", `ts=1 level=INFO msg="open`, `ts=1 level=INFO msg="a"b`, `ts=1 level=INFO msg=a"b`,
		`ts=1 level=INFO msg="bad \t escape"`, "1x=2 ts=1 level=INFO msg=x", "ts=1234567890123456789 level=INFO msg=x",
		`{"ts":1,"level":"INFO","msg":"x"`, `{"ts":1,"level":"INFO","msg":"x"} trailing`, `{"ts":1,"level":"INFO","msg":"x"}{}`,
		`{"ts":1.5,"level":"INFO","msg":"x"}`, `{"ts":1,"level":"INFO","msg":"x","r":1e3}`, `{"ts":"1","level":"INFO","msg":"x"}`,
		`{"ts":1,"level":"INFO","msg":42}`, `{"ts":1,"level":"INFO","msg":"x","n":null}`, `{"ts":1,"level":"INFO","msg":"x","o":{}}`,
		`{"ts":1,"level":"INFO","msg":"x","a":[]}`, `{"ts":1,"level":"INFO","msg":"x","big":1234567890123456789}`, `{}`, `[1]`, `null`,
	} {
		if r, ok := la.ParseLine("s", line); ok {
			t.Errorf("ParseLine(%q) = %+v, want dropped", line, r)
		}
	}
}

func TestJSONParserAcceptsWhitespaceAndEighteenDigitIntegers(t *testing.T) {
	r := mustParse(t, "s", " { \"ts\" : 5 , \"level\" : \"DEBUG\" , \"msg\" : \"\\u00e9\" , \"n\" : -123456789012345678 } \r\n")
	if r.Message != "é" || r.Fields["n"] != "-123456789012345678" || r.TimestampMs != 5 {
		t.Fatalf("record = %+v", r)
	}
}

func TestFormattersRoundTrip(t *testing.T) {
	fields := map[string]string{"reason": "insufficient funds", "empty": "", "eq": "a=b", "q": `say "hi"`, "p": "C:\\tmp\nx", "c": "\x01"}
	for _, line := range []string{
		la.FormatJSONLine(1001, la.LevelWarn, "card\tdeclined", fields),
		la.FormatKeyValueLine(1001, la.LevelWarn, "card declined", map[string]string{"reason": "insufficient funds", "eq": "a=b"}),
	} {
		r := mustParse(t, "svc", line)
		if r.TimestampMs != 1001 || r.Level != la.LevelWarn {
			t.Fatalf("round trip of %q = %+v", line, r)
		}
	}
	if got := la.FormatKeyValueLine(0, la.LevelDebug, "tick", nil); got != "ts=0 level=DEBUG msg=tick" {
		t.Fatalf("kv = %q", got)
	}
	if got := la.FormatJSONLine(1, la.LevelInfo, "x", map[string]string{"b": "2", "a": "\x01"}); got != `{"ts":1,"level":"INFO","msg":"x","a":"\u0001","b":"2"}` {
		t.Fatalf("json = %q", got)
	}
}

func TestServiceLoggerWritesThroughTheSink(t *testing.T) {
	var got []string
	sink := func(service, line string) { got = append(got, service+"|"+line) }
	logger, err := la.NewServiceLogger("orders", la.FormatKV, func() int64 { return 7 }, sink)
	if err != nil {
		t.Fatal(err)
	}
	line := logger.Log(la.LevelInfo, "order created", map[string]string{"order_id": "42"})
	if line != `ts=7 level=INFO msg="order created" order_id=42` || !reflect.DeepEqual(got, []string{"orders|" + line}) {
		t.Fatalf("line = %q, sink = %v", line, got)
	}
	if _, err := la.NewServiceLogger("x", "xml", nil, sink); err == nil {
		t.Fatal("unknown format accepted")
	}
}

func messages(records []la.LogRecord) []string {
	var out []string
	for _, r := range records {
		out = append(out, r.Message)
	}
	return out
}

func sample() *la.Aggregator {
	a := la.NewAggregator()
	a.Ingest("orders", `{"ts":30,"level":"WARN","msg":"c","order_id":"1"}`)
	a.Ingest("payments", "ts=10 level=INFO msg=a order_id=1")
	a.Ingest("payments", "not a line")
	a.Ingest("orders", "ts=20 level=ERROR msg=b order_id=2")
	a.Ingest("gateway", "ts=10 level=DEBUG msg=a2")
	return a
}

func query(t *testing.T, a *la.Aggregator, q la.LogQuery) []string {
	t.Helper()
	hits, err := a.Query(q)
	if err != nil {
		t.Fatal(err)
	}
	return messages(hits)
}

func TestIngestCountsDroppedLinesAndKeepsArrivalOrder(t *testing.T) {
	a := sample()
	if a.DroppedCount() != 1 || !reflect.DeepEqual(messages(a.Records()), []string{"c", "a", "b", "a2"}) {
		t.Fatalf("dropped = %d, records = %v", a.DroppedCount(), messages(a.Records()))
	}
}

func TestQuerySortsByTimeThenArrival(t *testing.T) {
	if got := query(t, sample(), la.LogQuery{}); !reflect.DeepEqual(got, []string{"a", "a2", "b", "c"}) {
		t.Fatalf("query = %v", got)
	}
}

func TestQueryFiltersCombineWithAnd(t *testing.T) {
	a := sample()
	cases := []struct {
		q    la.LogQuery
		want []string
	}{
		{la.LogQuery{Service: "orders"}, []string{"b", "c"}},
		{la.LogQuery{MinLevel: "warn"}, []string{"b", "c"}},
		{la.LogQuery{FromTs: la.Ms(10), ToTs: la.Ms(30)}, []string{"a", "a2", "b"}},
		{la.LogQuery{FromTs: la.Ms(10), ToTs: la.Ms(10)}, nil},
		{la.LogQuery{Fields: map[string]string{"order_id": "1"}}, []string{"a", "c"}},
		{la.LogQuery{Service: "orders", Fields: map[string]string{"order_id": "1"}, MinLevel: "ERROR"}, nil},
		{la.LogQuery{Service: "billing"}, nil},
	}
	for _, c := range cases {
		if got := query(t, a, c.q); !reflect.DeepEqual(got, c.want) {
			t.Errorf("%+v: got %v, want %v", c.q, got, c.want)
		}
	}
}

func TestInvalidQueriesReturnErrors(t *testing.T) {
	a := sample()
	if _, err := a.Query(la.LogQuery{MinLevel: "TRACE"}); !errors.Is(err, la.ErrUnknownLevel) {
		t.Fatalf("unknown level err = %v", err)
	}
	if _, err := a.Query(la.LogQuery{FromTs: la.Ms(10), ToTs: la.Ms(5)}); !errors.Is(err, la.ErrInvalidQuery) {
		t.Fatalf("reversed range err = %v", err)
	}
	if _, err := a.CountByLevel(la.LogQuery{MinLevel: "loud"}); err == nil {
		t.Fatal("CountByLevel accepted an unknown level")
	}
}

func TestCountByLevelIncludesZeroCounts(t *testing.T) {
	counts, err := sample().CountByLevel(la.LogQuery{Service: "orders"})
	if err != nil {
		t.Fatal(err)
	}
	want := map[la.LogLevel]int{la.LevelDebug: 0, la.LevelInfo: 0, la.LevelWarn: 1, la.LevelError: 1}
	if !reflect.DeepEqual(counts, want) {
		t.Fatalf("counts = %v", counts)
	}
}

func TestParseLevelAndString(t *testing.T) {
	if l, err := la.ParseLevel("Error"); err != nil || l != la.LevelError || l.String() != "ERROR" {
		t.Fatalf("ParseLevel = %v, %v", l, err)
	}
	if _, err := la.ParseLevel("warning"); !errors.Is(err, la.ErrUnknownLevel) {
		t.Fatalf("err = %v", err)
	}
}

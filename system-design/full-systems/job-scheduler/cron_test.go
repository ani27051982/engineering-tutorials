// Tests of the cron parser and the next-fire calculation, including the
// daylight-saving rules (spring forward and fall back) in two time zones.
//
// Author: Animesh Kumar Dubey

package scheduler

import (
	"strings"
	"testing"
	"time"
)

func mustZone(t *testing.T, name string) *time.Location {
	t.Helper()
	loc, err := LoadZone(name)
	if err != nil {
		t.Fatal(err)
	}
	return loc
}

func utc(s string) time.Time {
	t, err := time.Parse(time.RFC3339, s)
	if err != nil {
		panic(err)
	}
	return t.UTC()
}

func fmtTimes(ts []time.Time, loc *time.Location) string {
	var parts []string
	for _, t := range ts {
		parts = append(parts, t.In(loc).Format("01-02 15:04:05 MST"))
	}
	return strings.Join(parts, ", ")
}

func TestParseCronFields(t *testing.T) {
	cases := []struct {
		expr  string
		after string
		want  []string // UTC
	}{
		{"*/15 9-17 * * MON-FRI", "2026-01-02T16:50:00Z", []string{"2026-01-02T17:00:00Z", "2026-01-02T17:15:00Z", "2026-01-02T17:30:00Z"}},
		{"0 0 1 1 *", "2026-06-01T00:00:00Z", []string{"2027-01-01T00:00:00Z"}},
		{"@hourly", "2026-01-01T10:59:59Z", []string{"2026-01-01T11:00:00Z", "2026-01-01T12:00:00Z"}},
		{"@weekly", "2026-01-01T00:00:00Z", []string{"2026-01-04T00:00:00Z"}},    // the first Sunday
		{"0 12 * * 7", "2026-01-01T00:00:00Z", []string{"2026-01-04T12:00:00Z"}}, // 7 is Sunday too
		{"5/20 * * * *", "2026-01-01T00:00:00Z", []string{"2026-01-01T00:05:00Z", "2026-01-01T00:25:00Z", "2026-01-01T00:45:00Z"}},
		{"0 0 29 2 *", "2026-01-01T00:00:00Z", []string{"2028-02-29T00:00:00Z"}}, // next leap day
		// both day fields restricted: the 13th OR a Friday (Vixie rule)
		{"0 0 13 * FRI", "2026-02-01T00:00:00Z", []string{"2026-02-06T00:00:00Z", "2026-02-13T00:00:00Z", "2026-02-20T00:00:00Z"}},
		// one of them a star: AND
		{"0 0 */2 * FRI", "2026-02-01T00:00:00Z", []string{"2026-02-13T00:00:00Z", "2026-02-27T00:00:00Z"}},
		{"*/20 * * * * *", "2026-01-01T00:00:50Z", []string{"2026-01-01T00:01:00Z", "2026-01-01T00:01:20Z"}}, // 6 fields
		{"0 0 ? JAN,jul *", "2026-02-01T00:00:00Z", []string{"2026-07-01T00:00:00Z", "2026-07-02T00:00:00Z"}},
	}
	for _, c := range cases {
		s, err := ParseCron(c.expr)
		if err != nil {
			t.Fatalf("%q: %v", c.expr, err)
		}
		got := s.Times(utc(c.after), utc(c.after).AddDate(5, 0, 0), time.UTC, len(c.want))
		for i, w := range c.want {
			if i >= len(got) || !got[i].Equal(utc(w)) {
				t.Fatalf("%q after %s: got %v, want %v", c.expr, c.after, got, c.want)
			}
		}
	}
}

func TestParseCronErrors(t *testing.T) {
	for _, expr := range []string{"", "* * * *", "60 * * * *", "* 24 * * *", "* * 0 * *", "* * * 13 *", "* * * * 8",
		"*/0 * * * *", "5-1 * * * *", "a * * * *", "@every 5m", "* * * * * * *", "? * * * *"} {
		if _, err := ParseCron(expr); err == nil {
			t.Errorf("%q parsed, want an error", expr)
		}
	}
	spec := JobSpec{Cron: "0 0 30 2 *"}
	spec.Defaults()
	if _, _, err := spec.Validate(); err == nil || !strings.Contains(err.Error(), "never fires") {
		t.Fatalf("February 30th: %v", err)
	}
}

// New York springs forward on 2026-03-08 (02:00 EST -> 03:00 EDT) and
// falls back on 2026-11-01 (02:00 EDT -> 01:00 EST).
func TestDST_0230Job_SpringForwardRunsOnceAtGapEnd(t *testing.T) {
	ny := mustZone(t, "America/New_York")
	s := MustParseCron("30 2 * * *")
	got := s.Times(utc("2026-03-06T12:00:00Z"), utc("2026-03-10T12:00:00Z"), ny, 10)
	want := "03-07 02:30:00 EST, 03-08 03:00:00 EDT, 03-09 02:30:00 EDT, 03-10 02:30:00 EDT"
	if fmtTimes(got, ny) != want {
		t.Fatalf("got  %s\nwant %s", fmtTimes(got, ny), want)
	}
}

func TestDST_0230Job_FallBackRunsOnce(t *testing.T) {
	ny := mustZone(t, "America/New_York")
	s := MustParseCron("30 2 * * *")
	got := s.Times(utc("2026-10-31T12:00:00Z"), utc("2026-11-02T12:00:00Z"), ny, 10)
	want := "11-01 02:30:00 EST, 11-02 02:30:00 EST"
	if fmtTimes(got, ny) != want {
		t.Fatalf("got  %s\nwant %s", fmtTimes(got, ny), want)
	}
}

func TestDST_0130Job_FallBackRunsAtFirstOccurrenceOnly(t *testing.T) {
	ny := mustZone(t, "America/New_York")
	s := MustParseCron("30 1 * * *")
	got := s.Times(utc("2026-10-31T12:00:00Z"), utc("2026-11-02T12:00:00Z"), ny, 10)
	want := "11-01 01:30:00 EDT, 11-02 01:30:00 EST"
	if fmtTimes(got, ny) != want {
		t.Fatalf("got  %s\nwant %s", fmtTimes(got, ny), want)
	}
	if got[0] != utc("2026-11-01T05:30:00Z") {
		t.Fatalf("first occurrence is 05:30 UTC, got %v", got[0])
	}
}

func TestDST_IntervalJobsFollowRealTime(t *testing.T) {
	ny := mustZone(t, "America/New_York")
	hourly := MustParseCron("0 * * * *")
	day := func(y, m, d int) (time.Time, time.Time) {
		start := time.Date(y, time.Month(m), d, 0, 0, 0, 0, ny)
		return start.Add(-time.Second), start.AddDate(0, 0, 1).Add(-time.Second)
	}
	a, b := day(2026, 3, 8)
	if n := len(hourly.Times(a, b, ny, 100)); n != 23 {
		t.Fatalf("spring-forward day has 23 hours, hourly job fired %d times", n)
	}
	a, b = day(2026, 11, 1)
	got := hourly.Times(a, b, ny, 100)
	if len(got) != 25 {
		t.Fatalf("fall-back day has 25 hours, hourly job fired %d times", len(got))
	}
	if fmtTimes(got[1:3], ny) != "11-01 01:00:00 EDT, 11-01 01:00:00 EST" {
		t.Fatalf("01:00 should fire twice: %s", fmtTimes(got[1:3], ny))
	}
	// every 15 minutes across the gap: 01:45 EST is followed by 03:00 EDT, 15 real minutes later
	q := MustParseCron("*/15 * * * *")
	g := q.Times(utc("2026-03-08T06:40:00Z"), utc("2026-03-08T07:20:00Z"), ny, 10)
	if fmtTimes(g, ny) != "03-08 01:45:00 EST, 03-08 03:00:00 EDT, 03-08 03:15:00 EDT" {
		t.Fatalf("got %s", fmtTimes(g, ny))
	}
}

func TestDST_FixedHourJobInsideTheGapFiresOnce(t *testing.T) {
	ny := mustZone(t, "America/New_York")
	s := MustParseCron("*/15 2 * * *") // 02:00, 02:15, 02:30, 02:45: none of them exist on 03-08
	got := s.Times(utc("2026-03-08T05:00:00Z"), utc("2026-03-08T12:00:00Z"), ny, 10)
	if fmtTimes(got, ny) != "03-08 03:00:00 EDT" {
		t.Fatalf("got %s", fmtTimes(got, ny))
	}
}

func TestDST_London(t *testing.T) {
	lon := mustZone(t, "Europe/London") // 2026-03-29 01:00 -> 02:00; 2026-10-25 02:00 -> 01:00
	s := MustParseCron("30 1 * * *")
	got := s.Times(utc("2026-03-28T12:00:00Z"), utc("2026-03-30T12:00:00Z"), lon, 10)
	if fmtTimes(got, lon) != "03-29 02:00:00 BST, 03-30 01:30:00 BST" {
		t.Fatalf("spring: %s", fmtTimes(got, lon))
	}
	got = s.Times(utc("2026-10-24T12:00:00Z"), utc("2026-10-26T12:00:00Z"), lon, 10)
	if fmtTimes(got, lon) != "10-25 01:30:00 BST, 10-26 01:30:00 GMT" {
		t.Fatalf("autumn: %s", fmtTimes(got, lon))
	}
}

func TestNextIsStrictlyAfterAndMonotonic(t *testing.T) {
	ny := mustZone(t, "America/New_York")
	for _, expr := range []string{"*/7 * * * *", "30 1 * * *", "0 2 * * *", "*/30 * * * *", "0 0 * * *"} {
		s := MustParseCron(expr)
		prev := utc("2026-10-30T00:00:00Z")
		for i := 0; i < 400; i++ {
			n := s.Next(prev, ny)
			if !n.After(prev) {
				t.Fatalf("%q: Next(%v) = %v is not after", expr, prev, n)
			}
			prev = n
		}
	}
}

func TestLoadZoneRejectsUnknown(t *testing.T) {
	if _, err := LoadZone("Mars/Olympus_Mons"); err == nil {
		t.Fatal("unknown zone accepted")
	}
}

// bruteForce walks real time minute by minute and applies the two rules at
// the top of cron.go literally: the slow, obvious version of Next.
func bruteForce(s *Schedule, from, to time.Time, loc *time.Location) []time.Time {
	matches := func(c time.Time) bool {
		return s.matchDay(c) && s.hours&(1<<uint(c.Hour())) != 0 && s.minutes&(1<<uint(c.Minute())) != 0
	}
	wall := func(t time.Time) time.Time {
		_, offset := t.In(loc).Zone()
		return t.UTC().Add(time.Duration(offset) * time.Second)
	}
	start := from.Add(-26 * time.Hour)
	shown := map[time.Time]bool{}
	prev := wall(start)
	var out []time.Time
	for x := start; !x.After(to); x = x.Add(time.Minute) {
		c := wall(x)
		fire := matches(c) && (s.hourStar || !shown[c])
		shown[c] = true
		for g := prev.Add(time.Minute); g.Before(c) && !s.hourStar; g = g.Add(time.Minute) {
			fire = fire || matches(g) // the clock skipped g: the job runs when the gap ends
		}
		if prev = c; fire && x.After(from) {
			out = append(out, x)
		}
	}
	return out
}

func TestNextAgreesWithABruteForceWalk(t *testing.T) {
	for _, zone := range []string{"America/New_York", "Europe/London", "Australia/Lord_Howe", "Asia/Kolkata", "Pacific/Apia"} {
		loc := mustZone(t, zone)
		for _, day := range []string{"2026-03-07", "2026-03-28", "2026-04-04", "2026-10-03", "2026-10-24", "2026-10-31", "2011-12-29"} {
			from := utc(day + "T00:00:00Z")
			to := from.Add(3 * 24 * time.Hour)
			for _, expr := range []string{"*/7 * * * *", "30 1 * * *", "15,45 0-3 * * *", "0 0 * * *", "*/20 */2 * * *", "0 3 * * *"} {
				s := MustParseCron(expr)
				if got, want := fmtTimes(s.Times(from, to, loc, 10000), loc), fmtTimes(bruteForce(s, from, to, loc), loc); got != want {
					t.Errorf("%s %q from %s:\ngot  %s\nwant %s", zone, expr, day, got, want)
				}
			}
		}
	}
}

// Near a clock change Next once tested every second of an hour or more: a
// tick over 300 every-second jobs took seconds, longer than a lease. The
// work is measured in allocations, so the test does not depend on the machine.
func TestNextIsCheapAroundAClockChange(t *testing.T) {
	ny := mustZone(t, "America/New_York")
	s := MustParseCron("* * * * * *")
	for _, after := range []string{"2026-06-10T12:00:00Z", "2026-03-08T06:59:58Z", "2026-03-08T12:00:00Z", "2026-11-01T05:30:00Z",
		"2026-11-01T05:59:59Z", "2026-11-01T12:00:00Z"} {
		at := utc(after)
		if allocs := testing.AllocsPerRun(5, func() { s.Next(at, ny) }); allocs > 50 {
			t.Errorf("Next(%s) made %.0f allocations", after, allocs)
		}
		if next := s.Next(at, ny); !next.Equal(at.Add(time.Second)) {
			t.Errorf("Next(%s) = %v", after, next)
		}
	}
}

func TestALeapDayOnAGivenWeekdayFiresAgain(t *testing.T) {
	s := MustParseCron("0 0 29 2 */7") // the weekday field starts with *: both day fields must match
	at := utc("2026-01-01T00:00:00Z")
	for _, want := range []string{"2032-02-29T00:00:00Z", "2060-02-29T00:00:00Z", "2088-02-29T00:00:00Z", "2128-02-29T00:00:00Z"} {
		if at = s.Next(at, nil); !at.Equal(utc(want)) {
			t.Fatalf("got %v, want %s", at, want)
		}
	}
}

func TestLoadZoneRefusesTheHostsOwnZone(t *testing.T) {
	if _, err := LoadZone("Local"); err == nil {
		t.Fatal(`"Local" accepted: the fire time would depend on the machine`)
	}
}

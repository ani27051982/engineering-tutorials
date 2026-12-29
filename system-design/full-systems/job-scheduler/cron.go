// A cron expression parser and next-fire-time calculator, written from
// scratch, with time zones and daylight-saving rules.
//
// Expressions have five fields (minute hour day-of-month month day-of-week)
// or six with a leading seconds field, as in Quartz. Each field takes `*`,
// numbers, ranges `a-b`, steps `*/n`, `a-b/n` and `a/n`, lists `a,b,c`, and
// month and weekday names (JAN-DEC, SUN-SAT). Day-of-week 7 is Sunday, `?`
// means `*` in the two day fields, and @yearly, @monthly, @weekly, @daily,
// @midnight and @hourly are macros. When both day fields are restricted a
// day matches if either matches (the classic Vixie cron rule).
//
// Daylight saving, decided once and tested (cron_test.go):
//
//   - Spring forward (a local time that never happens, such as 02:30 on the
//     day clocks jump from 02:00 to 03:00): a job with a fixed hour runs
//     once, at the first instant after the gap (03:00 local). A job whose
//     hour field starts with `*` (an interval job, such as every 15
//     minutes) simply has no runs in the missing hour.
//   - Fall back (a local time that happens twice, such as 01:30 on the day
//     clocks go from 02:00 back to 01:00): a fixed-hour job runs once, at
//     the first occurrence. An interval job runs at both, so "every hour"
//     still means every real hour.
//
// This is close to what cronie does (it also treats a job whose minute field
// starts with `*` as an interval job); other schedulers differ (some skip
// the missing time entirely), which is why the policy is written down.
//
// Author: Animesh Kumar Dubey

package scheduler

import (
	"errors"
	"fmt"
	"math/bits"
	"strconv"
	"strings"
	"time"
	_ "time/tzdata" // embed the zone database so tests behave the same on every machine
)

// Schedule is a parsed cron expression.
type Schedule struct {
	expr        string
	withSeconds bool
	seconds     uint64 // bit n set: second n matches
	minutes     uint64
	hours       uint64
	dom         uint64 // bits 1-31
	months      uint64 // bits 1-12
	dow         uint64 // bits 0-6, Sunday = 0
	domStar     bool   // the day-of-month field starts with * (or is ?)
	dowStar     bool
	hourStar    bool // interval job for daylight saving: the hour field starts with *
}

var cronMacros = map[string]string{
	"@yearly": "0 0 1 1 *", "@annually": "0 0 1 1 *", "@monthly": "0 0 1 * *",
	"@weekly": "0 0 * * 0", "@daily": "0 0 * * *", "@midnight": "0 0 * * *", "@hourly": "0 * * * *",
}

type cronField struct {
	name     string
	min, max int
	names    map[string]int
	question bool // ? allowed
}

var (
	fSecond = cronField{name: "second", min: 0, max: 59}
	fMinute = cronField{name: "minute", min: 0, max: 59}
	fHour   = cronField{name: "hour", min: 0, max: 23}
	fDom    = cronField{name: "day-of-month", min: 1, max: 31, question: true}
	fMonth  = cronField{name: "month", min: 1, max: 12, names: map[string]int{
		"JAN": 1, "FEB": 2, "MAR": 3, "APR": 4, "MAY": 5, "JUN": 6,
		"JUL": 7, "AUG": 8, "SEP": 9, "OCT": 10, "NOV": 11, "DEC": 12}}
	fDow = cronField{name: "day-of-week", min: 0, max: 7, question: true, names: map[string]int{
		"SUN": 0, "MON": 1, "TUE": 2, "WED": 3, "THU": 4, "FRI": 5, "SAT": 6}}
)

// ParseCron parses a 5-field or 6-field cron expression or a macro.
func ParseCron(expr string) (*Schedule, error) {
	text := strings.TrimSpace(expr)
	if m, ok := cronMacros[strings.ToLower(text)]; ok {
		text = m
	} else if strings.HasPrefix(text, "@") {
		return nil, fmt.Errorf("cron %q: unknown macro", expr)
	}
	parts := strings.Fields(text)
	s := &Schedule{expr: strings.TrimSpace(expr)}
	switch len(parts) {
	case 5:
		s.seconds = 1 // second 0
	case 6:
		s.withSeconds = true
		bits, _, err := parseCronField(parts[0], fSecond)
		if err != nil {
			return nil, fmt.Errorf("cron %q: %w", expr, err)
		}
		s.seconds = bits
		parts = parts[1:]
	default:
		return nil, fmt.Errorf("cron %q: want 5 or 6 fields, got %d", expr, len(parts))
	}
	var err error
	if s.minutes, _, err = parseCronField(parts[0], fMinute); err != nil {
		return nil, fmt.Errorf("cron %q: %w", expr, err)
	}
	if s.hours, s.hourStar, err = parseCronField(parts[1], fHour); err != nil {
		return nil, fmt.Errorf("cron %q: %w", expr, err)
	}
	if s.dom, s.domStar, err = parseCronField(parts[2], fDom); err != nil {
		return nil, fmt.Errorf("cron %q: %w", expr, err)
	}
	if s.months, _, err = parseCronField(parts[3], fMonth); err != nil {
		return nil, fmt.Errorf("cron %q: %w", expr, err)
	}
	if s.dow, s.dowStar, err = parseCronField(parts[4], fDow); err != nil {
		return nil, fmt.Errorf("cron %q: %w", expr, err)
	}
	if s.dow&(1<<7) != 0 { // 7 is Sunday too
		s.dow = s.dow&^(1<<7) | 1
	}
	return s, nil
}

// MustParseCron is ParseCron for expressions known to be valid.
func MustParseCron(expr string) *Schedule {
	s, err := ParseCron(expr)
	if err != nil {
		panic(err)
	}
	return s
}

func parseCronField(text string, f cronField) (bits uint64, star bool, err error) {
	if text == "" {
		return 0, false, fmt.Errorf("empty %s field", f.name)
	}
	star = strings.HasPrefix(text, "*") || text == "?"
	for _, part := range strings.Split(text, ",") {
		rng, step, hasStep := part, 1, false
		if i := strings.IndexByte(part, '/'); i >= 0 {
			rng, hasStep = part[:i], true
			step, err = strconv.Atoi(part[i+1:])
			if err != nil || step <= 0 {
				return 0, false, fmt.Errorf("bad step in %s field %q", f.name, part)
			}
		}
		var lo, hi int
		switch {
		case rng == "*" || (rng == "?" && f.question):
			lo, hi = f.min, f.max
			if f.name == "day-of-week" {
				hi = 6
			}
		case strings.Contains(rng, "-"):
			a, b, _ := strings.Cut(rng, "-")
			if lo, err = cronValue(a, f); err != nil {
				return 0, false, err
			}
			if hi, err = cronValue(b, f); err != nil {
				return 0, false, err
			}
		default:
			if lo, err = cronValue(rng, f); err != nil {
				return 0, false, err
			}
			hi = lo
			if hasStep { // "5/15" means 5, 20, 35, 50
				hi = f.max
			}
		}
		if lo > hi {
			return 0, false, fmt.Errorf("%s range %d-%d is backwards", f.name, lo, hi)
		}
		for v := lo; v <= hi; v += step {
			bits |= 1 << uint(v)
		}
	}
	return bits, star, nil
}

func cronValue(s string, f cronField) (int, error) {
	if v, ok := f.names[strings.ToUpper(s)]; ok {
		return v, nil
	}
	v, err := strconv.Atoi(s)
	if err != nil {
		return 0, fmt.Errorf("bad %s value %q", f.name, s)
	}
	if v < f.min || v > f.max {
		return 0, fmt.Errorf("%s value %d out of range %d-%d", f.name, v, f.min, f.max)
	}
	return v, nil
}

// String returns the expression as written.
func (s *Schedule) String() string { return s.expr }

// HasSeconds reports whether the expression has a seconds field.
func (s *Schedule) HasSeconds() bool { return s.withSeconds }

// IntervalJob reports whether the hour field starts with * (see the
// daylight-saving rules at the top of this file).
func (s *Schedule) IntervalJob() bool { return s.hourStar }

func (s *Schedule) matchDay(d time.Time) bool {
	if s.months&(1<<uint(d.Month())) == 0 {
		return false
	}
	domOK := s.dom&(1<<uint(d.Day())) != 0
	dowOK := s.dow&(1<<uint(d.Weekday())) != 0
	if s.domStar || s.dowStar {
		return domOK && dowOK
	}
	return domOK || dowOK
}

// searchYears bounds the search. A leap day falls on a given weekday every
// 28 years, or 40 across a century without a leap day, so 41 years covers
// every expression that ever fires ("0 0 29 2 */7": 2032, 2060, ...).
const searchYears = 41

// firstMatch returns the first matching wall-clock time in [from, to), as a
// naive UTC time (the wall clock's digits read as if they were UTC).
func (s *Schedule) firstMatch(from, to time.Time) (time.Time, bool) {
	day := time.Date(from.Year(), from.Month(), from.Day(), 0, 0, 0, 0, time.UTC)
	for ; day.Before(to); day = day.AddDate(0, 0, 1) {
		if !s.matchDay(day) {
			continue
		}
		for hb := s.hours; hb != 0; hb &= hb - 1 { // visit only the set bits
			hour := day.Add(time.Duration(bits.TrailingZeros64(hb)) * time.Hour)
			if !hour.Add(time.Hour).After(from) {
				continue
			}
			for mb := s.minutes; mb != 0; mb &= mb - 1 {
				minute := hour.Add(time.Duration(bits.TrailingZeros64(mb)) * time.Minute)
				if !minute.Add(time.Minute).After(from) {
					continue
				}
				for sb := s.seconds; sb != 0; sb &= sb - 1 {
					if c := minute.Add(time.Duration(bits.TrailingZeros64(sb)) * time.Second); !c.Before(from) {
						return c, c.Before(to)
					}
				}
			}
		}
	}
	return time.Time{}, false
}

// Next returns the first fire time strictly after `after`, in loc (nil
// means UTC). It returns the zero time if the expression never fires.
//
// Between two clock changes wall time runs in step with real time, so Next
// goes from one change to the next and asks each stretch for its first
// matching wall time. The two rules at the top of this file apply where two
// stretches meet: what the clock skips and what it shows twice.
func (s *Schedule) Next(after time.Time, loc *time.Location) time.Time {
	if loc == nil {
		loc = time.UTC
	}
	from := after.Truncate(time.Second).Add(time.Second).UTC()
	limit := from.AddDate(searchYears, 0, 0)
	wall := func(t time.Time, zoneAt time.Time) time.Time { // the wall clock at t if the offset of zoneAt applied
		_, offset := zoneAt.In(loc).Zone()
		return t.Add(time.Duration(offset) * time.Second)
	}
	for from.Before(limit) {
		start, end := from.In(loc).ZoneBounds()
		start, end = start.UTC(), end.UTC()
		last := end.IsZero() || end.After(limit)
		if last {
			end = limit
		}
		first, stop := wall(from, from), wall(end, from)
		if !s.hourStar && !start.IsZero() {
			// After a fall back the clock shows an hour again: a fixed-hour
			// job already had it, so begin where the stretch before ended.
			if shown := wall(start, start.Add(-time.Second)); first.Before(shown) {
				first = shown
			}
		}
		if c, ok := s.firstMatch(first, stop); ok {
			return from.Add(c.Sub(wall(from, from)))
		}
		if last {
			break
		}
		if !s.hourStar { // a time in the gap runs once, when the gap ends
			if _, ok := s.firstMatch(stop, wall(end, end)); ok {
				return end
			}
		}
		from = end
	}
	return time.Time{}
}

// Times returns up to limit fire times in (after, until].
func (s *Schedule) Times(after, until time.Time, loc *time.Location, limit int) []time.Time {
	var out []time.Time
	t := after
	for len(out) < limit {
		t = s.Next(t, loc)
		if t.IsZero() || t.After(until) {
			break
		}
		out = append(out, t)
	}
	return out
}

// ErrNeverFires is returned for expressions with no fire time, such as
// "0 0 30 2 *" (February 30th).
var ErrNeverFires = errors.New("the cron expression never fires")

// LoadZone loads an IANA time zone name ("" means UTC). It refuses "Local",
// which Go accepts as the zone of the machine: a job must not depend on it.
func LoadZone(name string) (*time.Location, error) {
	if name == "" || name == "UTC" {
		return time.UTC, nil
	}
	if name == "Local" {
		return nil, errors.New("unknown time zone Local")
	}
	return time.LoadLocation(name)
}

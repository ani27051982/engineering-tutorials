// Crawler-trap defences: session ids stripped from URLs, and caps on path
// depth, repeated path segments, URL length and URLs per pattern per host.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"net/url"
	"sort"
	"strings"
)

// Reasons a URL is skipped by the trap guard.
const (
	SkipTrapLength  = "trap-url-too-long"
	SkipTrapDepth   = "trap-path-depth"
	SkipTrapRepeat  = "trap-repeated-segment"
	SkipTrapPattern = "trap-pattern-cap"
)

// TrapConfig sets the limits; zero values take the defaults.
type TrapConfig struct {
	MaxURLLength      int // default 256 characters
	MaxPathDepth      int // default 12 path segments
	MaxSegmentRepeats int // a segment may appear at most this often in one path; default 2
	// MaxPerPattern caps the URLs of one shape on one host; default 50.
	// The shape replaces numeric path segments and numeric query values
	// with "#" (see Shape), so /calendar?month=7&year=2026 and
	// /calendar?month=8&year=2026 share "/calendar?month=#&year=#".
	MaxPerPattern int
	// SessionParams are query keys removed from every URL (compared without
	// case); nil means DefaultSessionParams.
	SessionParams []string
}

// DefaultSessionParams are query keys that carry a session, not content.
var DefaultSessionParams = []string{"jsessionid", "phpsessid", "sessionid", "session_id", "sid", "aspsessionid", "cfid", "cftoken"}

// TrapGuard decides whether a newly found URL looks like a crawler trap.
//
// Depth and page limits (Config.MaxDepth, MaxPages) bound a trap but
// waste the budget on it: a calendar with a "next month" link eats every
// page of a 10,000-page budget if MaxDepth is high. The guard stops traps
// by their shape instead, so the budget goes to real pages:
//
//   - session ids in the URL (?sid=..., ;jsessionid=...) make every visit
//     a new URL for the same page: they are removed (Clean);
//   - paths that grow forever (/a/b/c/d/...) or repeat (/a/b/a/b/a/b/,
//     typical of a relative link that resolves one level deeper each
//     time) are refused;
//   - generated pages (calendars, search result pages, sort orders) have
//     the same shape with different numbers: at most MaxPerPattern of one
//     shape per host are accepted.
//
// It belongs to one crawl (or, in a cluster, to the node that owns the
// host), so its counts are not shared. When a host moves to another node
// its counts are rebuilt there from the URLs accepted so far (RestoreHost).
type TrapGuard struct {
	cfg      TrapConfig
	session  map[string]bool
	patterns map[string]map[string]int // host -> shape -> URLs accepted
	Trapped  map[string]int            // reason -> URLs refused
}

// NewTrapGuard returns a guard with cfg's limits.
func NewTrapGuard(cfg TrapConfig) *TrapGuard {
	if cfg.MaxURLLength <= 0 {
		cfg.MaxURLLength = 256
	}
	if cfg.MaxPathDepth <= 0 {
		cfg.MaxPathDepth = 12
	}
	if cfg.MaxSegmentRepeats <= 0 {
		cfg.MaxSegmentRepeats = 2
	}
	if cfg.MaxPerPattern <= 0 {
		cfg.MaxPerPattern = 50
	}
	if cfg.SessionParams == nil {
		cfg.SessionParams = DefaultSessionParams
	}
	g := &TrapGuard{cfg: cfg, session: map[string]bool{}, patterns: map[string]map[string]int{}, Trapped: map[string]int{}}
	for _, p := range cfg.SessionParams {
		g.session[strings.ToLower(p)] = true
	}
	return g
}

// Clean removes session ids from a normalised URL: session query keys and
// ";name=value" path parameters such as ;jsessionid=. The result is still
// normalised (the remaining query keys keep their sorted order).
func (g *TrapGuard) Clean(normalized string) string {
	u, err := url.Parse(normalized)
	if err != nil {
		return normalized
	}
	changed := false
	// Work on the escaped path, segment by segment: only the session
	// parameter goes, and %2F stays an escaped slash.
	if escaped := u.EscapedPath(); strings.Contains(escaped, ";") {
		segs := strings.Split(escaped, "/")
		for i, seg := range segs {
			segs[i] = g.cleanSegment(seg)
		}
		if cleaned := strings.Join(segs, "/"); cleaned != escaped {
			if p, err := url.PathUnescape(cleaned); err == nil {
				u.Path, u.RawPath = p, cleaned
				changed = true
			}
		}
	}
	if u.RawQuery != "" {
		var kept []string
		for _, kv := range strings.Split(u.RawQuery, "&") {
			k := kv
			if eq := strings.IndexByte(kv, '='); eq >= 0 {
				k = kv[:eq]
			}
			if g.session[strings.ToLower(k)] {
				changed = true
				continue
			}
			kept = append(kept, kv)
		}
		u.RawQuery = strings.Join(kept, "&")
	}
	if !changed {
		return normalized
	}
	// Normalise again: "..;sid=1" has become a real "..", and robots.txt must
	// be asked about the path the server will see.
	cleaned, err := Normalize(u.String(), nil)
	if err != nil {
		return normalized
	}
	return cleaned
}

// cleanSegment drops the session parameters of one path segment
// ("shop;v=1;jsessionid=A" becomes "shop;v=1").
func (g *TrapGuard) cleanSegment(seg string) string {
	parts := strings.Split(seg, ";")
	kept := parts[:1]
	for _, p := range parts[1:] {
		if name, _, ok := strings.Cut(p, "="); ok && g.session[strings.ToLower(name)] {
			continue
		}
		kept = append(kept, p)
	}
	return strings.Join(kept, ";")
}

// Structure checks what the URL alone shows (length, depth, repeated
// segments). It returns a Skip reason, or "" when the URL looks fine.
func (g *TrapGuard) Structure(normalized string) string {
	reason := g.structure(normalized)
	if reason != "" {
		g.Trapped[reason]++
	}
	return reason
}

func (g *TrapGuard) structure(normalized string) string {
	if len(normalized) > g.cfg.MaxURLLength {
		return SkipTrapLength
	}
	u, err := url.Parse(normalized)
	if err != nil {
		return ""
	}
	segs := strings.FieldsFunc(u.Path, func(r rune) bool { return r == '/' })
	if len(segs) > g.cfg.MaxPathDepth {
		return SkipTrapDepth
	}
	count := map[string]int{}
	for _, s := range segs {
		count[s]++
		if count[s] > g.cfg.MaxSegmentRepeats {
			return SkipTrapRepeat
		}
	}
	return ""
}

// Admit counts a new URL against its host's pattern cap and reports
// SkipTrapPattern once the cap is reached. Call it only for URLs that are
// new (after the seen test), so repeats do not use the cap.
func (g *TrapGuard) Admit(normalized string) string {
	host, shape := HostOf(normalized), Shape(normalized)
	if g.patterns[host][shape] >= g.cfg.MaxPerPattern {
		g.Trapped[SkipTrapPattern]++
		return SkipTrapPattern
	}
	g.count(host, shape)
	return ""
}

func (g *TrapGuard) count(host, shape string) {
	if g.patterns[host] == nil {
		g.patterns[host] = map[string]int{}
	}
	g.patterns[host][shape]++
}

// RestoreHost sets the counts of a host taken over from another node to the
// URLs accepted for it so far, so a move does not give every shape a new cap.
func (g *TrapGuard) RestoreHost(host string, accepted []string) {
	delete(g.patterns, host)
	for _, u := range accepted {
		g.count(host, Shape(u))
	}
}

// Shape is the pattern generated pages share: the path with every purely
// numeric segment replaced by "#" (/2026/07/ becomes /#/#/), and the query
// with every numeric value replaced by "#" (?month=7 becomes ?month=#).
//
// Digits inside a segment are kept on purpose: /p1, /p2 ... /p5000 or
// /post-17 are ordinary content pages with ids, and a cap of 50 on
// "/p#" would stop a real site at 50 pages (TestShapeKeepsIDsInsideSegments).
// The price is that a site paginating with /page/7 (a numeric segment) is
// capped too, usually a fair trade: deep pagination is rarely worth more
// than its first pages.
func Shape(normalized string) string {
	u, err := url.Parse(normalized)
	if err != nil {
		return normalized
	}
	segs := strings.Split(u.EscapedPath(), "/")
	for i, seg := range segs {
		if isNumeric(seg) {
			segs[i] = "#"
		}
	}
	s := strings.Join(segs, "/")
	if u.RawQuery != "" {
		var keys []string
		for _, kv := range strings.Split(u.RawQuery, "&") {
			k, v, _ := strings.Cut(kv, "=")
			if isNumeric(v) {
				v = "#"
			}
			keys = append(keys, k+"="+v)
		}
		sort.Strings(keys)
		s += "?" + strings.Join(keys, "&")
	}
	return s
}

func isNumeric(s string) bool {
	if s == "" {
		return false
	}
	for i := 0; i < len(s); i++ {
		if s[i] < '0' || s[i] > '9' {
			return false
		}
	}
	return true
}

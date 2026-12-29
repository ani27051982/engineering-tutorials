// Tolerant HTML scanner that extracts links, base URL, title, visible text and
// robots meta tags, and resolves the page's links.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"html"
	"net/url"
	"strings"
)

// Page is what the crawler takes from one HTML document.
type Page struct {
	// Links are the href values of <a> tags, exactly as written (not yet
	// resolved or normalised), in document order. rel="nofollow" links are
	// left out.
	Links []string
	// Base is the <base href> value, if the page has one; relative links
	// resolve against it instead of the page URL.
	Base string
	// Title is the text of <title>.
	Title string
	// Text is the visible text (tags, scripts, styles and comments removed,
	// entities decoded, whitespace collapsed). Duplicate detection uses it.
	Text string
	// NoFollow is set by <meta name="robots" content="nofollow">: the page
	// may be indexed but none of its links should be followed.
	NoFollow bool
}

// ParseHTML scans an HTML document for links, the base URL, the title, the
// visible text and the robots meta tag.
//
// It is a small tolerant scanner, not a full HTML5 parser (that lives in
// golang.org/x/net/html, outside the standard library). It handles what
// matters for crawling: quoted and unquoted attributes in any case,
// comments, and the raw-text <script> and <style> elements whose contents
// must not be mistaken for tags or text.
func ParseHTML(body []byte) Page {
	s := string(body)
	var p Page
	var text, title strings.Builder
	inTitle := false
	for i := 0; i < len(s); {
		lt := strings.IndexByte(s[i:], '<')
		if lt < 0 {
			text.WriteString(s[i:])
			break
		}
		chunk := s[i : i+lt]
		if inTitle {
			title.WriteString(chunk) // the title is metadata, not page text
		} else {
			text.WriteString(chunk)
		}
		i += lt
		if strings.HasPrefix(s[i:], "<!--") {
			end := strings.Index(s[i+4:], "-->")
			if end < 0 {
				break
			}
			i += 4 + end + 3
			continue
		}
		if strings.HasPrefix(s[i:], "<!") || strings.HasPrefix(s[i:], "<?") {
			// <!doctype ...>, <![CDATA[...]]> and <?xml ...?> are not text.
			end := strings.IndexByte(s[i:], '>')
			if end < 0 {
				break
			}
			i += end + 1
			continue
		}
		name, attrs, closing, next := readTag(s, i)
		if next <= i { // a stray "<" that starts no tag is text
			text.WriteByte('<')
			i++
			continue
		}
		i = next
		text.WriteByte(' ') // tags separate words: "a<br>b" is two words
		switch {
		case name == "title":
			inTitle = !closing
		case closing:
		case name == "script" || name == "style":
			// Raw text: skip to the matching end tag without parsing.
			i = endTag(s, i, name)
		case name == "a":
			href, ok := attrs["href"]
			if ok && !hasToken(attrs["rel"], "nofollow") {
				p.Links = append(p.Links, href)
			}
		case name == "base":
			if href, ok := attrs["href"]; ok && p.Base == "" {
				p.Base = href
			}
		case name == "meta":
			if strings.EqualFold(attrs["name"], "robots") && hasToken(strings.ReplaceAll(attrs["content"], ",", " "), "nofollow") {
				p.NoFollow = true
			}
		}
	}
	p.Title = strings.Join(strings.Fields(html.UnescapeString(title.String())), " ")
	p.Text = strings.Join(strings.Fields(html.UnescapeString(text.String())), " ")
	return p
}

// endTag returns the position of the next "</name" (in any case) at or after
// i, or len(s). It compares in place: lower-casing the rest of the page for
// every <script> would make parsing quadratic in the page size, and would
// shift positions, because lower-casing can change the length of a text.
func endTag(s string, i int, name string) int {
	for {
		lt := strings.Index(s[i:], "</")
		if lt < 0 {
			return len(s)
		}
		i += lt
		if after := i + 2; after+len(name) <= len(s) && strings.EqualFold(s[after:after+len(name)], name) {
			return i
		}
		i += 2
	}
}

// readTag reads the tag that starts at s[i] == '<'. It returns the lower-case
// tag name, its attributes (names lower-cased, values entity-decoded),
// whether it is a closing tag, and the index just after '>'. next <= i means
// "not a tag".
func readTag(s string, i int) (name string, attrs map[string]string, closing bool, next int) {
	j := i + 1
	if j < len(s) && s[j] == '/' {
		closing = true
		j++
	}
	start := j
	for j < len(s) && isNameChar(s[j]) {
		j++
	}
	if j == start {
		return "", nil, false, i
	}
	name = strings.ToLower(s[start:j])
	attrs = map[string]string{}
	for j < len(s) {
		for j < len(s) && (isSpace(s[j]) || s[j] == '/') {
			j++
		}
		if j >= len(s) {
			break
		}
		if s[j] == '>' {
			return name, attrs, closing, j + 1
		}
		ks := j
		for j < len(s) && !isSpace(s[j]) && s[j] != '=' && s[j] != '>' && s[j] != '/' {
			j++
		}
		key := strings.ToLower(s[ks:j])
		for j < len(s) && isSpace(s[j]) {
			j++
		}
		val := ""
		if j < len(s) && s[j] == '=' {
			j++
			for j < len(s) && isSpace(s[j]) {
				j++
			}
			if j < len(s) && (s[j] == '"' || s[j] == '\'') {
				q := s[j]
				end := strings.IndexByte(s[j+1:], q)
				if end < 0 {
					return name, attrs, closing, len(s)
				}
				val = s[j+1 : j+1+end]
				j += end + 2
			} else {
				vs := j
				for j < len(s) && !isSpace(s[j]) && s[j] != '>' {
					j++
				}
				val = s[vs:j]
			}
		}
		if _, dup := attrs[key]; !dup && key != "" { // first attribute wins, like browsers
			attrs[key] = html.UnescapeString(val)
		}
	}
	return name, attrs, closing, len(s)
}

func isNameChar(c byte) bool {
	return 'a' <= c && c <= 'z' || 'A' <= c && c <= 'Z' || '0' <= c && c <= '9' || c == '-'
}

func isSpace(c byte) bool { return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f' }

// hasToken reports whether the space-separated list contains tok (any case).
func hasToken(list, tok string) bool {
	for _, f := range strings.Fields(list) {
		if strings.EqualFold(f, tok) {
			return true
		}
	}
	return false
}

// ExtractLinks resolves and normalises the links of a parsed page fetched
// from pageURL. Links the crawler cannot follow (mailto:, javascript:,
// garbage) are dropped, and each URL appears once, in first-seen order.
func ExtractLinks(pageURL string, p Page) []string {
	base, err := url.Parse(pageURL)
	if err != nil {
		return nil
	}
	if p.Base != "" {
		if b, err := base.Parse(p.Base); err == nil {
			base = b
		}
	}
	seen := map[string]bool{}
	var out []string
	for _, l := range p.Links {
		n, err := Normalize(l, base)
		if err != nil || seen[n] {
			continue
		}
		seen[n] = true
		out = append(out, n)
	}
	return out
}

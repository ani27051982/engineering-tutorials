// Unit tests for extract.go in the web-crawler package.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"reflect"
	"testing"
)

func TestParseHTML(t *testing.T) {
	doc := `<!doctype html><HTML><head><Title>  A &amp; B </Title>
<base href="/docs/"><meta name="ROBOTS" content="index,nofollow"></head>
<body><p>Hello&nbsp;<b>world</b></p>
<A HREF="one">1</A> <a href='two' class=x>2</a> <a href=three>3</a>
<a rel="external nofollow" href="ad">ad</a> <a name="anchor">no href</a>
<!-- <a href="commented">x</a> -->
<script>if (a < b) { document.write("<a href='scripted'>") }</script>
<style>a { color: red } /* <a href="styled"> */</style>
<a href="four?x=1&amp;y=2">4</a> 3 < 4 is text</body></HTML>`
	p := ParseHTML([]byte(doc))
	if want := []string{"one", "two", "three", "four?x=1&y=2"}; !reflect.DeepEqual(p.Links, want) {
		t.Errorf("links %q, want %q", p.Links, want)
	}
	if p.Title != "A & B" || p.Base != "/docs/" || !p.NoFollow {
		t.Errorf("title %q base %q nofollow %v", p.Title, p.Base, p.NoFollow)
	}
	if want := "Hello world 1 2 3 ad no href 4 3 < 4 is text"; p.Text != want {
		t.Errorf("text %q\nwant %q", p.Text, want)
	}
}

func TestParseHTMLTolerance(t *testing.T) {
	for _, doc := range []string{"", "<", "<a href=", "<a href='unterminated", "<!-- never closed", "<script>no end", "plain text"} {
		_ = ParseHTML([]byte(doc)) // must not panic or loop
	}
	if p := ParseHTML([]byte(`<a href="x" href="y">`)); len(p.Links) != 1 || p.Links[0] != "x" {
		t.Errorf("first duplicate attribute wins: %q", p.Links)
	}
}

func TestExtractLinks(t *testing.T) {
	p := Page{Base: "/blog/", Links: []string{"post-1", "post-1#top", "/about", "mailto:x@y", "javascript:void(0)",
		"http://other.test:80/", "post-1?utm_source=feed", "../", ""}}
	got := ExtractLinks("http://site.test/index.html", p)
	want := []string{"http://site.test/blog/post-1", "http://site.test/about", "http://other.test/", "http://site.test/"}
	if got = got[:len(got):len(got)]; !reflect.DeepEqual(got[:4], want) {
		t.Errorf("got %q", got)
	}
	// The empty href resolves to the base itself.
	if got[len(got)-1] != "http://site.test/blog/" || len(got) != 5 {
		t.Errorf("got %q", got)
	}
	if ExtractLinks("::bad", p) != nil {
		t.Error("an unparsable page URL yields no links")
	}
}

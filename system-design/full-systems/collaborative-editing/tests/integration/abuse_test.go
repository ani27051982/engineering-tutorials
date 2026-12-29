//go:build integration

// What the API does with requests that are wrong, hostile or badly timed:
// operations built to break the server, borrowed client ids, sessions that
// start counting again, readers who lose access while they wait, moves that
// cannot happen, and revisions that are gone.
//
// Author: Animesh Kumar Dubey
package integration

import (
	"bufio"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"strings"
	"testing"
	"time"

	collab "tutorials/system-design/full-systems/collaborative-editing"
)

// raw sends body as it is and returns the status and the answer.
func (e *env) raw(method, path, user, body string) (int, string) {
	e.t.Helper()
	req, _ := http.NewRequest(method, e.url+path, strings.NewReader(body))
	req.Header.Set("X-User", user)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		e.t.Fatalf("%s %s: %v", method, path, err)
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(resp.Body)
	return resp.StatusCode, string(data)
}

func (e *env) text(doc string) docResp {
	e.t.Helper()
	var d docResp
	if code, _ := e.call("GET", "/docs/"+doc, "alice", nil, &d); code != 200 {
		e.t.Fatalf("read %s: %d", doc, code)
	}
	return d
}

// Bug: component lengths were added up without a limit. These three add up
// to 12 on a computer (they wrap around), so the operation passed the length
// check, was written to the log and then crashed the server's code, now and
// each time the document was loaded again.
func TestAnOperationWithHugeLengthsIsRefusedAndNothingBreaks(t *testing.T) {
	e := start(t, collab.ClusterConfig{})
	e.create("d", "Hello, world", nil)
	for _, op := range []string{
		"[9223372036854775807,-9223372036854775807,14]",
		"[9223372036854775807,9223372036854775807,14]",
		"[-9223372036854775808]", "[99999999999999999999]", "[1.5]", "[true]", `{"a":1}`, `[""]`, "[0]", "null",
	} {
		if code, out := e.raw("POST", "/docs/d/ops", "alice", `{"client":"x","seq":1,"rev":0,"op":`+op+`}`); code != 400 {
			t.Errorf("op %s = %d %s, want 400", op, code, out)
		}
	}
	if e.c.Store.LastRev("d") != 0 {
		t.Fatal("a refused operation reached the log")
	}
	if code, r := e.submit("d", "alice", "x", 1, 0, collab.InsertAt(12, 12, "!")); code != 200 || r.Rev != 1 {
		t.Fatalf("a normal edit afterwards: %d %+v", code, r)
	}
}

// Bug: the de-duplication table was keyed by the client id alone, which every
// reader sees in the stream. Bob sent one edit under alice's id with a huge
// sequence number, and every later edit of alice was answered "duplicate"
// and thrown away. The same with "restore:alice" switched off her restores.
func TestAnotherUsersClientIDCannotSwallowEdits(t *testing.T) {
	e := start(t, collab.ClusterConfig{})
	e.create("d", "abc", map[string]string{"bob": "editor"})
	e.submit("d", "bob", "alice-laptop", 1000000, 0, collab.InsertAt(3, 3, "B"))
	e.submit("d", "bob", "restore:alice", 1000000, 1, collab.InsertAt(4, 4, "C"))
	if code, r := e.submit("d", "alice", "alice-laptop", 1, 2, collab.InsertAt(5, 0, "ALICE ")); code != 200 || r.Dup || r.Rev != 3 {
		t.Fatalf("alice's edit: %d %+v", code, r)
	}
	if got := e.text("d").Text; got != "ALICE abcBC" {
		t.Fatalf("text %q", got)
	}
	if code, out := e.raw("POST", "/docs/d/restore?rev=0", "alice", ""); code != 200 || e.text("d").Text != "abc" {
		t.Fatalf("restore: %d %s, text %q", code, out, e.text("d").Text)
	}
}

// Bug: a page that was reloaded but kept its client id counts from 1 again.
// Its new edits were taken for resends of old ones: answered 200, lost.
func TestAReusedSequenceNumberIsRefusedInsteadOfSwallowed(t *testing.T) {
	e := start(t, collab.ClusterConfig{SnapshotEvery: 4, KeepLog: 2})
	e.create("d", "", nil)
	for i := 1; i <= 3; i++ {
		e.submit("d", "alice", "tab", i, i-1, collab.InsertAt(i-1, i-1, "x"))
	}
	// Real resends: byte for byte, and rebased onto a later revision by a
	// client that has read on in the meantime.
	e.submit("d", "alice", "phone", 1, 1, collab.InsertAt(1, 0, "P")) // rev 4 after revs 2 and 3
	for _, r := range []struct {
		rev int
		op  collab.Op
	}{{2, collab.InsertAt(2, 0, "P")}, {3, collab.InsertAt(3, 0, "P")}} {
		if code, got := e.submit("d", "alice", "phone", 1, r.rev, r.op); code != 200 || !got.Dup || got.Rev != 4 {
			t.Errorf("resend rebased onto rev %d: %d %+v", r.rev, code, got)
		}
	}
	// The reloaded page: read revision 4, count from 1, with new text.
	cl := collab.NewClient("tab", 4, e.text("d").Text)
	o, _ := cl.Local(collab.InsertAt(4, 4, "NEW"))
	code, out := e.raw("POST", "/docs/d/ops", "alice", mustJSON(o))
	if code != 422 || !strings.Contains(out, "new client id") {
		t.Fatalf("reused seq: %d %s, want 422", code, out)
	}
	// The same number and base as the last edit, other text.
	if code, got := e.submit("d", "alice", "phone", 1, 3, collab.InsertAt(3, 0, "Q")); code != 422 {
		t.Fatalf("another edit under a used number: %d %+v, want 422", code, got)
	}
	// With a new client id the edit goes in.
	if code, got := e.submit("d", "alice", "tab-2", 1, 4, o.Op); code != 200 || got.Dup {
		t.Fatalf("new session: %d %+v", code, got)
	}
	if got := e.text("d").Text; got != "PxxxNEW" {
		t.Fatalf("text %q", got)
	}
}

func mustJSON(v any) string {
	data, err := json.Marshal(v)
	if err != nil {
		panic(err)
	}
	return string(data)
}

// Bug: the body was read and decoded before the role was looked at, so a
// user without access could keep the server busy with a large operation.
func TestStrangersAreRefusedBeforeTheirBodyIsRead(t *testing.T) {
	e := start(t, collab.ClusterConfig{})
	e.create("d", "abc", nil)
	conn, err := net.Dial("tcp", strings.TrimPrefix(e.url, "http://"))
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	// The body is announced but never sent.
	fmt.Fprint(conn, "POST /docs/d/ops HTTP/1.1\r\nHost: x\r\nX-User: mallory\r\nContent-Length: 4000000\r\n\r\n")
	_ = conn.SetReadDeadline(time.Now().Add(5 * time.Second)) // the server gives up on a body only after 10 s
	line, err := bufio.NewReader(conn).ReadString('\n')
	if err != nil || !strings.Contains(line, " 403 ") {
		t.Fatalf("got %q, %v, want a 403 without the body", line, err)
	}
}

func TestBodiesOverTheLimitOrWithMoreThanOneValueAreRefused(t *testing.T) {
	e := start(t, collab.ClusterConfig{})
	e.create("d", "abc", nil)
	big := strings.Repeat("x", 1<<16)
	for _, c := range []struct {
		method, path, body string
		code               int
	}{
		{"PUT", "/docs/new", `{"text":"` + strings.Repeat("x", 1<<20) + `"}`, 413},
		{"POST", "/docs/d/ops", `{"client":"a","seq":1,"rev":0,"op":[3,"` + strings.Repeat("x", 4<<20) + `"]}`, 413},
		{"POST", "/docs/d/presence", `{"client":"` + big + `","rev":0,"pos":1}`, 413},
		{"POST", "/docs/d/comments", `{"rev":0,"pos":1,"text":"` + big + `"}`, 413},
		{"PUT", "/docs/d/acl", `{"user":"` + big + `","role":"viewer"}`, 413},
		{"POST", "/docs/d/ops", `{"client":"a","seq":1,"rev":0,"op":[3,"x"]} {}`, 400},
		{"POST", "/docs/d/ops", `{"client":"a","seq":1,"rev":0,"op":[3,"x"`, 400},
		{"POST", "/docs/d/ops", `{"client":"` + strings.Repeat("c", 129) + `","seq":1,"rev":0,"op":[3,"x"]}`, 400},
		{"POST", "/docs/d/presence", `{"client":"` + strings.Repeat("c", 129) + `","rev":0,"pos":1}`, 400},
		{"PUT", "/docs/" + strings.Repeat("d", 129), "", 400},
	} {
		if code, out := e.raw(c.method, c.path, "alice", c.body); code != c.code {
			t.Errorf("%s %.40s with %d bytes = %d %.200s, want %d", c.method, c.path, len(c.body), code, out, c.code)
		}
	}
	if e.c.Store.LastRev("d") != 0 {
		t.Fatal("a refused operation reached the log")
	}
}

// stream opens an SSE stream and returns its lines on a channel that is
// closed when the stream ends.
func (e *env) stream(path, user string) (<-chan string, func()) {
	e.t.Helper()
	req, _ := http.NewRequest("GET", e.url+path, nil)
	req.Header.Set("X-User", user)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		e.t.Fatal(err)
	}
	if resp.StatusCode != 200 {
		e.t.Fatalf("stream %s: %d", path, resp.StatusCode)
	}
	lines := make(chan string, 100)
	go func() {
		defer close(lines)
		for sc := bufio.NewScanner(resp.Body); sc.Scan(); {
			if sc.Text() != "" {
				lines <- sc.Text()
			}
		}
	}()
	return lines, func() { resp.Body.Close() }
}

// Bug: the role was checked when a stream opened and never again. Somebody
// who was removed went on receiving every edit.
func TestARemovedUserReceivesNothingMoreFromAnOpenStream(t *testing.T) {
	e := start(t, collab.ClusterConfig{RoleCacheTTL: 5 * time.Second})
	e.create("d", "", map[string]string{"bob": "viewer"})
	lines, stop := e.stream("/docs/d/events?since=0&max_ms=20000", "bob")
	defer stop()
	e.submit("d", "alice", "a", 1, 0, collab.InsertAt(0, 0, "public"))
	var got []string
	for len(got) < 3 { // event, id, data of revision 1
		got = append(got, <-lines)
	}
	if !strings.Contains(got[2], "public") {
		t.Fatalf("the open stream works: %q", got)
	}
	e.call("PUT", "/docs/d/acl", "alice", map[string]string{"user": "bob", "role": "none"}, nil)
	e.submit("d", "alice", "a", 2, 1, collab.InsertAt(6, 6, "SECRET"))
	rest := ""
	for l := range lines {
		rest += l + "\n"
	}
	if strings.Contains(rest, "SECRET") || !strings.HasPrefix(rest, "event: forbidden\n") {
		t.Fatalf("after bob was removed his stream said %q", rest)
	}
}

// Bug: the long-polls of the viewer relay and the CRDT relay checked the
// role only before they waited, so they handed out one more answer.
func TestLongPollsCheckTheRoleAgainAfterWaiting(t *testing.T) {
	for _, path := range []string{"/docs/d/ops?since=0", "/docs/d/view?since=0", "/crdt/d/ops?since=0"} {
		e := start(t, collab.ClusterConfig{RoleCacheTTL: 5 * time.Second})
		e.create("d", "", map[string]string{"bob": "viewer"})
		type answer struct {
			code int
			body string
		}
		got := make(chan answer, 1)
		go func() {
			code, body := e.raw("GET", path+"&wait_ms=20000", "bob", "")
			got <- answer{code, body}
		}()
		time.Sleep(50 * time.Millisecond) // usually waiting by now; the answer is a 403 either way
		e.call("PUT", "/docs/d/acl", "alice", map[string]string{"user": "bob", "role": "none"}, nil)
		e.submit("d", "alice", "a", 1, 0, collab.InsertAt(0, 0, "SECRET"))
		e.raw("POST", "/crdt/d/ops", "alice", `{"ops":["SECRET"]}`)
		e.c.Tick() // publishes to the viewer relay
		if a := <-got; a.code != 403 || strings.Contains(a.body, "SECRET") {
			t.Errorf("GET %s after bob was removed = %d %s, want 403", path, a.code, a.body)
		}
	}
}

// Bug: a server kept its cached roles when a document moved away. After the
// document came back within the cache's 5 s, a user removed in the meantime
// was an editor again.
func TestRolesCachedBeforeAMoveAreForgotten(t *testing.T) {
	e := start(t, collab.ClusterConfig{Nodes: 2, RoleCacheTTL: 5 * time.Second})
	e.create("d", "", map[string]string{"bob": "editor"})
	move := func(to string) {
		if code, out := e.raw("POST", "/admin/move?doc=d&node="+to, "", ""); code != 200 {
			t.Fatalf("move to %s: %d %s", to, code, out)
		}
	}
	move("n1")
	if code, _ := e.submit("d", "bob", "b", 1, 0, collab.InsertAt(0, 0, "x")); code != 200 {
		t.Fatalf("bob edits: %d", code)
	}
	move("n2")
	e.call("PUT", "/docs/d/acl", "alice", map[string]string{"user": "bob", "role": "none"}, nil)
	move("n1")
	if code, r := e.submit("d", "bob", "b", 2, 1, collab.InsertAt(1, 0, "y")); code != 403 {
		t.Fatalf("bob, removed while the document was on n2, edits on n1: %d %+v", code, r)
	}
}

// Bug: a move answered 200 without looking where the document ended up.
func TestAMoveThatCannotHappenIsRefusedAndChangesNothing(t *testing.T) {
	e := start(t, collab.ClusterConfig{})
	e.create("d", "", nil)
	e.text("d")
	where := func() collab.PlacementView { return e.c.Placements()[0] }
	from := where().Node
	down := map[string]string{"n1": "n2", "n2": "n3", "n3": "n1"}[from]
	e.raw("POST", "/admin/crash?node="+down, "", "")
	if code, out := e.raw("POST", "/admin/move?doc=d&node="+down, "", ""); code != 503 {
		t.Errorf("move to a crashed server = %d %s, want 503", code, out)
	}
	if code, out := e.raw("POST", "/admin/move?doc=d&node=n9", "", ""); code != 404 {
		t.Errorf("move to an unknown server = %d %s, want 404", code, out)
	}
	if code, out := e.raw("POST", "/admin/move?doc=nope&node=n1", "", ""); code != 404 {
		t.Errorf("move of an unknown document = %d %s, want 404", code, out)
	}
	if p := where(); p.Node != from || !p.LeaseLive || len(e.c.Placement.Pins()) != 0 {
		t.Errorf("a refused move left %+v, pins %v", p, e.c.Placement.Pins())
	}
	to := map[string]string{"n1": "n3", "n2": "n1", "n3": "n2"}[from]
	if code, out := e.raw("POST", "/admin/move?doc=d&node="+to, "", ""); code != 200 || where().Node != to {
		t.Errorf("move to %s = %d %s, the document is on %s", to, code, out, where().Node)
	}
}

func TestWithEveryServerDownTheAnswerIs503(t *testing.T) {
	e := start(t, collab.ClusterConfig{Nodes: 1})
	e.create("d", "", nil)
	e.raw("POST", "/admin/crash?node=n1", "", "")
	if code, out := e.raw("GET", "/docs/d", "alice", ""); code != 503 {
		t.Fatalf("no server left: %d %s, want 503", code, out)
	}
}

// Bug: history said that any revision after the start of the log can be
// restored. The text is rebuilt from a snapshot, so the first one is the
// first snapshot the log still reaches back to.
func TestHistorySaysFromWhereEveryRevisionCanBeRestored(t *testing.T) {
	e := start(t, collab.ClusterConfig{SnapshotEvery: 10, KeepLog: 15})
	e.create("d", "", nil)
	for i := 1; i <= 48; i++ {
		e.submit("d", "alice", "a", i, i-1, collab.InsertAt(i-1, i-1, "x"))
	}
	var h struct {
		StartsAfter int `json:"log_starts_after"`
		From        int `json:"restorable_from"`
	}
	e.call("GET", "/docs/d/history", "alice", nil, &h)
	if h.StartsAfter != 25 || h.From != 30 {
		t.Fatalf("%+v, want the log after 25 and every revision from 30", h)
	}
	for rev := h.StartsAfter + 1; rev <= 48; rev++ {
		text, err := e.c.Store.TextAt("d", rev)
		if (err == nil) != (rev >= h.From) || (err == nil && len(text) != rev) {
			t.Errorf("rev %d: %q, %v", rev, text, err)
		}
	}
	if code, _ := e.raw("POST", "/docs/d/restore?rev=29", "alice", ""); code != 410 {
		t.Errorf("restore 29 = %d, want 410", code)
	}
}

// Bug: a stream from a compacted revision answered 200 and "event:
// reconnect"; the client connected again, with the same revision, for ever.
func TestAStreamFromAMissingRevisionGetsTheSameErrorAsAPoll(t *testing.T) {
	e := start(t, collab.ClusterConfig{Nodes: 1, SnapshotEvery: 5, KeepLog: 2})
	e.create("d", "", nil)
	for i := 1; i <= 12; i++ {
		e.submit("d", "alice", "a", i, i-1, collab.InsertAt(i-1, i-1, "x"))
	}
	for since, want := range map[int]int{1: 410, 99: 409, 12: 200} {
		for _, path := range []string{"ops?", "events?max_ms=20&"} {
			if code, out := e.raw("GET", fmt.Sprintf("/docs/d/%ssince=%d", path, since), "alice", ""); code != want {
				t.Errorf("%ssince=%d = %d %s, want %d", path, since, code, out, want)
			}
		}
	}
}

func TestEmptyListsAreNotNull(t *testing.T) {
	e := start(t, collab.ClusterConfig{})
	e.create("d", "", nil)
	for path, want := range map[string]string{"/docs/d/comments": `{"comments":[]}`, "/crdt/d/ops": `{"next":0,"ops":[]}`,
		"/docs/d/ops?since=0": `{"ops":[],"rev":0}`, "/docs/d/presence": `{"cursors":[],"seq":0}`} {
		if _, out := e.raw("GET", path, "alice", ""); strings.TrimSpace(out) != want {
			t.Errorf("GET %s = %s, want %s", path, out, want)
		}
	}
}

// A new stream starts with everyone's current cursor, and then carries every
// change, also when several clients move between two reads of the stream.
func TestAStreamCarriesEveryCursor(t *testing.T) {
	e := start(t, collab.ClusterConfig{Nodes: 1})
	e.create("d", "abcdef", map[string]string{"bob": "viewer", "carol": "viewer"})
	pos := func(user string, p int) {
		if code, _ := e.call("POST", "/docs/d/presence", user, map[string]any{"client": "tab", "rev": 0, "pos": p}, nil); code != 200 {
			t.Fatalf("presence: %d", code)
		}
	}
	pos("bob", 1)
	lines, stop := e.stream("/docs/d/events?since=0&max_ms=20000", "alice")
	defer stop()
	at := map[string]int{}
	read := func(want map[string]int) {
		t.Helper()
		for fmt.Sprint(at) != fmt.Sprint(want) {
			l, ok := <-lines
			if !ok {
				t.Fatalf("the stream ended with cursors at %v, want %v", at, want)
			}
			if data, ok := strings.CutPrefix(l, "data: "); ok {
				var cs []collab.Cursor
				_ = json.Unmarshal([]byte(data), &cs)
				for _, c := range cs {
					at[c.User] = c.Pos
				}
			}
		}
	}
	read(map[string]int{"bob": 1})
	for i := 0; i < 20; i++ {
		e.clock.Advance(time.Second)
		e.c.Tick() // renews the lease
		pos("bob", i%5)
		pos("carol", i%6)
		read(map[string]int{"bob": i % 5, "carol": i % 6})
	}
}

// Tests for names, tuples and errors.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"encoding/json"
	"errors"
	"strings"
	"testing"
)

func TestTuplesHaveOneTextForm(t *testing.T) {
	for _, s := range []string{"doc:readme#viewer@user:ann", "doc:readme#viewer@group:eng#member", "doc:a/b.c-d_e#parent@folder:F1"} {
		x, err := ParseTuple(s)
		if err != nil || x.String() != s {
			t.Errorf("%q became %q, %v", s, x, err)
		}
		b, _ := json.Marshal(x)
		var back Tuple
		if err := json.Unmarshal(b, &back); err != nil || back != x {
			t.Errorf("JSON %s became %v, %v", b, back, err)
		}
	}
}

func TestBadNamesAreRefused(t *testing.T) {
	for _, s := range []string{"", "doc", "doc:", ":x", "doc:x", "doc:x@user:y", "doc:x#viewer", "doc:x#viewer@", "doc:x#viewer@user",
		"doc:x#viewer@group:g#", "doc:x#@user:y", "doc:x y#viewer@user:z", "doc:x#viewer@user:a@b", "doc:x\n#viewer@user:y",
		"doc:" + strings.Repeat("x", 129) + "#viewer@user:y"} {
		if _, err := ParseTuple(s); !errors.Is(err, ErrBadRequest) {
			t.Errorf("%q: %v", s, err)
		}
	}
	var o Object
	var s Subject
	if o.UnmarshalText([]byte("nope")) == nil || s.UnmarshalText([]byte("a:b#")) == nil {
		t.Error("bad JSON text was accepted")
	}
	defer func() {
		if recover() == nil {
			t.Error("MustTuple accepted nonsense")
		}
	}()
	MustTuple("nonsense")
}

func TestSubjectsSortByTypeIDRelation(t *testing.T) {
	list := []Subject{set(t, "user:b"), set(t, "group:b#member"), set(t, "group:a#owner"), set(t, "group:a#member"), set(t, "user:a")}
	sortSubjects(list)
	got := ""
	for _, s := range list {
		got += s.String() + " "
	}
	if got != "group:a#member group:a#owner group:b#member user:a user:b " {
		t.Error(got)
	}
}

func TestClassify(t *testing.T) {
	if Classify(errors.New("surprise")).Status != 500 || Unavailable(errors.New("surprise")) || !Unavailable(ErrStoreDown) || Unavailable(ErrBadToken) {
		t.Error("wrong class")
	}
	if ErrBadToken.Error() == "" || Classify(ctxErr()) != ErrDeadline {
		t.Error("an ended context is a deadline")
	}
}

func ctxErr() error {
	ctx, cancel := RealClock().WithTimeout(ctx0, 0)
	defer cancel()
	return ctx.Err()
}

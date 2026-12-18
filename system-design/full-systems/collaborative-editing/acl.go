// Permissions: viewer, commenter, editor (and owner, who can also share).
//
// The role is checked on EVERY operation, not once when the user opens the
// document: sharing can change while a session is open, and a session that
// was allowed to edit at connect time must stop editing the moment the owner
// downgrades it (see the regression test for the connect-time-only bug).
//
// Author: Animesh Kumar Dubey
package collab

import (
	"errors"
	"fmt"
)

// Role is a user's access to one document.
type Role int

const (
	RoleNone Role = iota
	RoleViewer
	RoleCommenter
	RoleEditor
	RoleOwner
)

// Action is something a request wants to do.
type Action string

const (
	ActRead    Action = "read"
	ActComment Action = "comment"
	ActEdit    Action = "edit"
	ActShare   Action = "share"
)

// ErrForbidden is returned when the role does not allow the action.
var ErrForbidden = errors.New("forbidden")

var roleNames = map[Role]string{RoleNone: "none", RoleViewer: "viewer", RoleCommenter: "commenter", RoleEditor: "editor", RoleOwner: "owner"}

func (r Role) String() string { return roleNames[r] }

// MarshalText writes the role name.
func (r Role) MarshalText() ([]byte, error) { return []byte(r.String()), nil }

// ParseRole reads a role name.
func ParseRole(s string) (Role, error) {
	for r, n := range roleNames {
		if n == s {
			return r, nil
		}
	}
	return RoleNone, fmt.Errorf("unknown role %q (viewer, commenter, editor, owner, none)", s)
}

// minRole is the lowest role that may do each action.
var minRole = map[Action]Role{ActRead: RoleViewer, ActComment: RoleCommenter, ActEdit: RoleEditor, ActShare: RoleOwner}

// Allows reports whether the role may do the action.
func (r Role) Allows(a Action) bool { return r >= minRole[a] }

// Check returns ErrForbidden unless the role allows the action.
func Check(r Role, a Action) error {
	if r.Allows(a) {
		return nil
	}
	return fmt.Errorf("%w: role %s may not %s", ErrForbidden, r, a)
}

//! Mediator chat room + Memento editor: a user's compose box.
//!
//! A user writes a message in an `Editor`, undoes a typo through `History`
//! and sends it through the `ChatRoom`. Sending clears the box, as chat apps
//! do; when the room rejects the message, the draft is restored from the
//! snapshot taken just before the send instead of being lost.
//!
//! Author: Animesh Kumar Dubey

use std::rc::Rc;

use designpatterns::behavioral::mediator::{ChatError, ChatRoom, User};
use designpatterns::behavioral::memento::{Editor, History, MementoError, Snapshot};

struct ComposeBox {
    user: Rc<User>,
    editor: Editor,
    history: History<Snapshot>,
}

impl ComposeBox {
    fn new(user: &Rc<User>) -> Self {
        ComposeBox {
            user: Rc::clone(user),
            editor: Editor::new(),
            history: History::new(10).unwrap(),
        }
    }

    fn checkpoint(&mut self) {
        self.history.push(self.editor.save());
    }

    fn undo(&mut self) -> Result<(), MementoError> {
        let snapshot = self.history.pop()?;
        self.editor.restore(&snapshot)
    }

    /// Sends the draft (to everyone when `to` is `None`) and clears the box.
    fn send(&mut self, to: Option<&str>) -> Result<(), ChatError> {
        let before_send = self.editor.save();
        let text = self.editor.text().to_string();
        let len = text.chars().count();
        self.editor.move_to(len).unwrap();
        self.editor.backspace(len);
        let sent = match to {
            Some(name) => self.user.send_to(name, &text),
            None => self.user.send(&text).map(|_| ()),
        };
        if sent.is_err() {
            // The draft is not lost: put it back exactly, cursor included.
            self.editor.restore(&before_send).unwrap();
        }
        sent
    }
}

fn room_with_alice_and_bob() -> (ChatRoom, Rc<User>, Rc<User>) {
    let room = ChatRoom::new();
    let alice = User::new("alice", &room);
    let bob = User::new("bob", &room);
    room.join(&alice).unwrap();
    room.join(&bob).unwrap();
    (room, alice, bob)
}

#[test]
fn undo_a_typo_then_broadcast_the_corrected_draft() {
    let (_room, alice, bob) = room_with_alice_and_bob();
    let mut compose = ComposeBox::new(&alice);
    compose.editor.type_text("Meeting at ");
    compose.checkpoint();
    compose.editor.type_text("13:00 sharp");
    compose.undo().unwrap();
    compose.editor.type_text("14:00");
    compose.send(None).unwrap();
    assert_eq!(bob.received(), ["alice: Meeting at 14:00"]);
    assert_eq!(compose.editor.text(), "");
    assert_eq!(compose.undo(), Err(MementoError::EmptyHistory));
}

#[test]
fn rejected_direct_message_restores_the_draft() {
    let (_room, alice, bob) = room_with_alice_and_bob();
    let mut compose = ComposeBox::new(&alice);
    compose.editor.type_text("see you soon");
    compose.editor.move_to(3).unwrap();
    assert_eq!(
        compose.send(Some("carol")),
        Err(ChatError::NotMember("carol".into()))
    );
    assert_eq!(
        (compose.editor.text(), compose.editor.cursor()),
        ("see you soon", 3)
    );
    compose.send(Some("bob")).unwrap();
    assert_eq!(bob.received(), ["alice (direct): see you soon"]);
    assert_eq!(compose.editor.text(), "");
}

#[test]
fn recipient_leaving_mid_conversation_keeps_the_draft() {
    let (room, alice, bob) = room_with_alice_and_bob();
    let mut compose = ComposeBox::new(&alice);
    compose.editor.type_text("first");
    compose.send(Some("bob")).unwrap();
    room.leave(&bob).unwrap();
    compose.editor.type_text("second");
    assert!(compose.send(Some("bob")).is_err());
    assert_eq!(compose.editor.text(), "second");
    assert_eq!(bob.received(), ["alice (direct): first"]);
}

#[test]
fn sender_who_left_keeps_the_draft_for_after_rejoining() {
    let (room, alice, bob) = room_with_alice_and_bob();
    let mut compose = ComposeBox::new(&alice);
    room.leave(&alice).unwrap();
    compose.editor.type_text("back soon");
    assert!(compose.send(None).is_err());
    room.join(&alice).unwrap();
    compose.send(None).unwrap();
    assert_eq!(bob.received(), ["alice: back soon"]);
}

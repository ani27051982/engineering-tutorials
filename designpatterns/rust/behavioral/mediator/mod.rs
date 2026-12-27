//! # Mediator
//!
//! Users talk to a chat room, never to each other.
//!
//! * [`ChatRoom`] is the mediator: it owns the membership list and decides
//!   who receives what.
//! * [`User`] is a colleague: it knows its name, its room and its own inbox,
//!   and holds no reference to any other user.
//!
//! Rust note: users and the room point at each other, which in Rust means
//! shared ownership. A [`ChatRoom`] is a cheap, clonable handle
//! (`Rc<RefCell<..>>`); a user holds a handle to its room, and the room holds
//! only *weak* references to its members. That avoids a reference cycle (the
//! room never keeps a user alive) and still lets the room check identity with
//! `Rc::ptr_eq`. [`User::receive`] is private to this module, so in Rust only
//! the room can deliver a message: the compiler enforces "users never talk to
//! each other directly". Single-threaded, like the other lessons.
//!
//! Behaviour matches `designpatterns/fixtures/regression/mediator.json`.
//!
//! ```
//! use designpatterns::behavioral::mediator::{ChatRoom, User};
//! let room = ChatRoom::new();
//! let alice = User::new("alice", &room);
//! let bob = User::new("bob", &room);
//! room.join(&alice).unwrap();
//! room.join(&bob).unwrap();
//! assert_eq!(alice.send("hi").unwrap(), 1);
//! assert_eq!(bob.received(), ["alice: hi"]);
//! ```
//!
//! Author: Animesh Kumar Dubey

use std::cell::RefCell;
use std::fmt;
use std::rc::{Rc, Weak};

/// Why the room refused an operation. Nothing was delivered.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ChatError {
    /// The named sender or recipient is not in the room.
    NotMember(String),
    /// A member with this name already joined.
    AlreadyMember(String),
    /// A direct message to yourself.
    SelfMessage,
}

impl fmt::Display for ChatError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            ChatError::NotMember(n) => write!(f, "{n} is not in the room"),
            ChatError::AlreadyMember(n) => write!(f, "{n} is already in the room"),
            ChatError::SelfMessage => write!(f, "cannot send a direct message to yourself"),
        }
    }
}

impl std::error::Error for ChatError {}

/// A chat participant. It only talks to its room.
pub struct User {
    name: String,
    room: ChatRoom,
    inbox: RefCell<Vec<String>>,
}

impl User {
    /// Creates a user bound to `room`. Joining is a separate step.
    pub fn new(name: &str, room: &ChatRoom) -> Rc<User> {
        Rc::new(User {
            name: name.to_string(),
            room: room.clone(),
            inbox: RefCell::new(Vec::new()),
        })
    }

    /// The user's name.
    pub fn name(&self) -> &str {
        &self.name
    }

    /// Broadcasts `text` through the room; returns how many members received it.
    ///
    /// # Errors
    /// [`ChatError::NotMember`] if this user is not in the room.
    pub fn send(self: &Rc<Self>, text: &str) -> Result<usize, ChatError> {
        self.room.broadcast(self, text)
    }

    /// Sends `text` to one member, named rather than referenced.
    ///
    /// # Errors
    /// See [`ChatRoom::direct`].
    pub fn send_to(self: &Rc<Self>, recipient_name: &str, text: &str) -> Result<(), ChatError> {
        self.room.direct(self, recipient_name, text)
    }

    /// A copy of every message delivered to this user, oldest first.
    pub fn received(&self) -> Vec<String> {
        self.inbox.borrow().clone()
    }

    // Private: only the room (in this module) may deliver.
    fn receive(&self, message: String) {
        self.inbox.borrow_mut().push(message);
    }
}

impl fmt::Debug for User {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("User")
            .field("name", &self.name)
            .field("received", &self.inbox.borrow().len())
            .finish()
    }
}

/// The concrete mediator. Clones share one room. Members are kept in join
/// order, which is also delivery order.
#[derive(Clone, Default)]
pub struct ChatRoom {
    members: Rc<RefCell<Vec<Weak<User>>>>,
}

impl fmt::Debug for ChatRoom {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("ChatRoom")
            .field("members", &self.members())
            .finish()
    }
}

impl ChatRoom {
    /// An empty room.
    pub fn new() -> Self {
        Self::default()
    }

    /// Live members in join order. A user dropped by its owner is gone.
    fn live(&self) -> Vec<Rc<User>> {
        self.members
            .borrow()
            .iter()
            .filter_map(Weak::upgrade)
            .collect()
    }

    fn find(&self, name: &str) -> Option<Rc<User>> {
        self.live().into_iter().find(|u| u.name == name)
    }

    // Identity, not just the name: an outsider who shares a member's name
    // must not be able to speak for that member.
    fn is_member(&self, user: &Rc<User>) -> bool {
        self.find(&user.name).is_some_and(|m| Rc::ptr_eq(&m, user))
    }

    /// Adds `user` at the end of the delivery order.
    ///
    /// # Errors
    /// [`ChatError::AlreadyMember`] if a member with that name is in the room.
    pub fn join(&self, user: &Rc<User>) -> Result<(), ChatError> {
        if self.find(&user.name).is_some() {
            return Err(ChatError::AlreadyMember(user.name.clone()));
        }
        let mut members = self.members.borrow_mut();
        // Forget users that were dropped without leaving; their `Weak` entries
        // would otherwise pile up for as long as the room lives.
        members.retain(|w| w.strong_count() > 0);
        members.push(Rc::downgrade(user));
        Ok(())
    }

    /// Removes `user`; it keeps the messages it already received.
    ///
    /// # Errors
    /// [`ChatError::NotMember`] if `user` is not in the room.
    pub fn leave(&self, user: &Rc<User>) -> Result<(), ChatError> {
        if !self.is_member(user) {
            return Err(ChatError::NotMember(user.name.clone()));
        }
        // Also drops entries of users that no longer exist.
        self.members
            .borrow_mut()
            .retain(|w| w.upgrade().is_some_and(|m| !Rc::ptr_eq(&m, user)));
        Ok(())
    }

    /// Member names in join order.
    pub fn members(&self) -> Vec<String> {
        self.live().iter().map(|u| u.name.clone()).collect()
    }

    /// Delivers `"<sender>: <text>"` to every member except the sender and
    /// returns how many received it (0 when the sender is alone).
    ///
    /// # Errors
    /// [`ChatError::NotMember`] if `sender` is not in the room.
    pub fn broadcast(&self, sender: &Rc<User>, text: &str) -> Result<usize, ChatError> {
        if !self.is_member(sender) {
            return Err(ChatError::NotMember(sender.name.clone()));
        }
        // `live()` returns an owned list, so the members' RefCell is not
        // borrowed while messages are delivered.
        let recipients: Vec<Rc<User>> = self
            .live()
            .into_iter()
            .filter(|u| !Rc::ptr_eq(u, sender))
            .collect();
        for user in &recipients {
            user.receive(format!("{}: {text}", sender.name));
        }
        Ok(recipients.len())
    }

    /// Delivers `"<sender> (direct): <text>"` to `recipient_name` only.
    ///
    /// # Errors
    /// [`ChatError::NotMember`] if the sender or the recipient is not in the
    /// room; [`ChatError::SelfMessage`] if the recipient is the sender.
    pub fn direct(
        &self,
        sender: &Rc<User>,
        recipient_name: &str,
        text: &str,
    ) -> Result<(), ChatError> {
        if !self.is_member(sender) {
            return Err(ChatError::NotMember(sender.name.clone()));
        }
        let recipient = self
            .find(recipient_name)
            .ok_or_else(|| ChatError::NotMember(recipient_name.to_string()))?;
        if Rc::ptr_eq(&recipient, sender) {
            return Err(ChatError::SelfMessage);
        }
        recipient.receive(format!("{} (direct): {text}", sender.name));
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn room_of(names: &[&str]) -> (ChatRoom, Vec<Rc<User>>) {
        let room = ChatRoom::new();
        let users: Vec<Rc<User>> = names.iter().map(|n| User::new(n, &room)).collect();
        for u in &users {
            room.join(u).unwrap();
        }
        (room, users)
    }

    #[test]
    fn broadcast_reaches_everyone_but_the_sender_in_join_order() {
        let (room, u) = room_of(&["alice", "bob", "carol"]);
        assert_eq!(room.members(), ["alice", "bob", "carol"]);
        assert_eq!(u[1].send("hello").unwrap(), 2);
        assert_eq!(u[0].received(), ["bob: hello"]);
        assert_eq!(u[2].received(), ["bob: hello"]);
        assert!(u[1].received().is_empty());
    }

    #[test]
    fn a_lone_sender_reaches_nobody() {
        let (_room, u) = room_of(&["alice"]);
        assert_eq!(u[0].send("echo?").unwrap(), 0);
        assert!(u[0].received().is_empty());
    }

    #[test]
    fn direct_reaches_only_the_recipient() {
        let (_room, u) = room_of(&["alice", "bob", "carol"]);
        u[0].send_to("bob", "psst").unwrap();
        assert_eq!(u[1].received(), ["alice (direct): psst"]);
        assert!(u[2].received().is_empty());
    }

    #[test]
    fn errors_for_outsiders_absent_recipients_and_self() {
        let (room, u) = room_of(&["alice"]);
        let mallory = User::new("mallory", &room);
        assert_eq!(
            mallory.send("spam"),
            Err(ChatError::NotMember("mallory".into()))
        );
        assert_eq!(
            mallory.send_to("alice", "spam"),
            Err(ChatError::NotMember("mallory".into()))
        );
        assert_eq!(
            u[0].send_to("dave", "hi"),
            Err(ChatError::NotMember("dave".into()))
        );
        assert_eq!(u[0].send_to("alice", "me"), Err(ChatError::SelfMessage));
        assert!(u[0].received().is_empty());
        assert_eq!(
            ChatError::SelfMessage.to_string(),
            "cannot send a direct message to yourself"
        );
    }

    #[test]
    fn join_twice_and_leave_when_absent_are_errors() {
        let (room, u) = room_of(&["alice"]);
        assert_eq!(
            room.join(&u[0]),
            Err(ChatError::AlreadyMember("alice".into()))
        );
        let twin = User::new("alice", &room);
        assert_eq!(
            room.join(&twin),
            Err(ChatError::AlreadyMember("alice".into()))
        );
        assert_eq!(room.leave(&twin), Err(ChatError::NotMember("alice".into())));
        room.leave(&u[0]).unwrap();
        assert_eq!(room.leave(&u[0]), Err(ChatError::NotMember("alice".into())));
    }

    #[test]
    fn an_impostor_with_a_members_name_cannot_speak() {
        let (room, u) = room_of(&["alice", "bob"]);
        let impostor = User::new("alice", &room);
        assert!(impostor.send("I am alice").is_err());
        assert!(u[1].received().is_empty());
    }

    #[test]
    fn leaving_keeps_the_log_and_rejoining_goes_to_the_end() {
        let (room, u) = room_of(&["alice", "bob", "carol"]);
        u[1].send("one").unwrap();
        room.leave(&u[0]).unwrap();
        u[1].send("two").unwrap();
        assert_eq!(u[0].received(), ["bob: one"]);
        room.join(&u[0]).unwrap();
        assert_eq!(room.members(), ["bob", "carol", "alice"]);
        u[1].send("three").unwrap();
        assert_eq!(u[0].received(), ["bob: one", "bob: three"]);
    }

    #[test]
    fn dropped_users_do_not_pile_up_in_the_room() {
        let room = ChatRoom::new();
        for i in 0..100 {
            room.join(&User::new(&format!("guest{i}"), &room)).unwrap();
        }
        assert_eq!(room.members.borrow().len(), 1); // the last one, already dropped
    }

    #[test]
    fn a_dropped_user_is_no_longer_a_member_and_nothing_leaks() {
        let room = ChatRoom::new();
        let alice = User::new("alice", &room);
        let bob = User::new("bob", &room);
        room.join(&alice).unwrap();
        room.join(&bob).unwrap();
        let weak = Rc::downgrade(&bob);
        drop(bob);
        assert!(
            weak.upgrade().is_none(),
            "the room must not keep a user alive"
        );
        assert_eq!(room.members(), ["alice"]);
        assert_eq!(alice.send("anyone?").unwrap(), 0);
        assert!(format!("{room:?}").contains("alice"));
        assert!(format!("{alice:?}").contains("alice"));
    }
}
